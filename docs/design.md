# bullion-exchange — design

Status: draft for review · 2026-12-02

## 1. Intent

A retail precious-metals platform built as a small system of services: customers deposit euros, buy and sell
gold and silver at quoted prices, hold metal in a vault, pay a daily storage fee, and withdraw money.

The five existing repositories each prove one pattern in isolation (idempotent payouts, a double-entry ledger, a
resilient price feed, distributed tracing, exactly-once scheduling). This project shows them **working together
in one system**: a business process that crosses service boundaries, fails halfway, and still ends up correct.

It is a portfolio piece for a senior Java backend engineer. A reviewer should be able to open it, understand the
architecture in five minutes from the README, run it with one command, and find tests that prove each guarantee.

## 2. Goals, non-goals, anti-goals

**Goals**

- One end-to-end money flow that spans services and survives failures: *deposit → buy → sell → withdraw*.
- A saga with real compensation against an unreliable external party (the liquidity provider).
- Exactly-once *effects* over at-least-once messaging: outbox on every producer, inbox on every consumer.
- One trace per customer action across the gateway, every service, and Kafka.
- Invariants checked automatically after every system test and load test: the ledger sums to zero per asset,
  every balance equals its postings, the house's metal position equals the hedged position at the provider.
- Runs locally with `docker compose up`; deploys to Kubernetes with a Helm chart, smoke-tested in CI on `kind`.
- Architecture decisions written down as short ADRs.

**Non-goals**

- A real frontend. The API is documented with OpenAPI and a request collection; a UI adds work without showing
  backend skill.
- Real KYC, real banks or real market data. Every external party is a simulator with scriptable failures.
- An order book or matching engine. Customers trade against the house at a quoted price, as retail bullion
  platforms do.
- Multi-region, sharding, or service mesh.

**Anti-goals** — it fails even if it works when:

- it never ships because the scope grew (hence the milestones in §9; each one ends in a published, working state);
- it reads like a microservices tutorial: thin CRUD services with no hard problem between them;
- it contains anything from an employer's code, schemas or business rules;
- services are split so finely that a trade needs ten network hops to do what one transaction could.

## 3. Domain

| Concept | Meaning |
|---|---|
| Customer | Has a EUR wallet and metal holdings. Must be `VERIFIED` to trade or withdraw. |
| Quote | A price for one metal, side and quantity, valid for 10 seconds. Spread applied to the mid price. |
| Order | Execution of an accepted quote. State machine below. |
| Hold | Funds or metal reserved for an in-flight order or withdrawal; reduces the *available* balance. |
| Hedge | The house's offsetting trade at the liquidity provider, so it never carries open metal risk. |
| Storage fee | Daily fee on metal holdings, charged in EUR per business date. |

Metals: `XAU` (gold), `XAG` (silver). Money: `EUR`. Quantities in grams with 4 decimals, money with 2.

## 4. Architecture

```mermaid
flowchart LR
    C[Client] --> GW[gateway<br/>JWT · rate limit]
    GW --> CU[customer-service]
    GW --> TR[trading-service]
    GW --> PA[payment-service]
    GW --> LE[ledger-service]
    PR[price-service] -- prices.ticks --> K[(Kafka)]
    TR <-- commands / replies --> K
    LE <-- commands / replies --> K
    PA <-- commands / replies --> K
    BI[billing-service] -- fee commands --> K
    K -- events --> NO[notification-service]
    TR --> LP[[liquidity provider<br/>simulator]]
    PA --> BANK[[bank / PSP<br/>simulator]]
    PR --> MD[[market data<br/>simulators]]
```

| Service | Owns | Builds on |
|---|---|---|
| `gateway` | Routing, JWT validation (Keycloak), per-customer rate limits in Redis | — |
| `customer-service` | Customers, verification status, trading limits | — |
| `price-service` | Spot prices from two providers; publishes ticks; last-known price in Redis | resilient-price-feed |
| `trading-service` | Quotes, orders, the trade saga, hedging at the liquidity provider | new |
| `ledger-service` | Accounts, postings, holds, balances — the single source of truth for money and metal | gold-trading-ledger |
| `payment-service` | Deposits via PSP webhooks, withdrawals via bank payouts | idempotent-payouts |
| `billing-service` | Daily storage fees, exactly once per customer per business date | exactly-once-scheduler |
| `notification-service` | Customer emails (simulated) from domain events; consumer-side deduplication | new |

Seven services plus a gateway. Each owns its database (separate PostgreSQL databases; one server locally).

### Communication rules

- **Writes across services go through Kafka**, never synchronous HTTP: commands and replies on per-service topics,
  domain events on per-aggregate topics.
- **Every producer writes to an outbox** in the same transaction as its state change; a relay publishes with
  `FOR UPDATE SKIP LOCKED`. **Every consumer records message ids in an inbox** in the same transaction as its
  effect. Together: at-least-once delivery, exactly-once effect.
- **Synchronous HTTP only for reads** that the caller cannot answer from its own data, and only from the gateway.
  `trading-service` prices quotes from its own cache of `prices.ticks`, so a quote never calls another service.
- Records are keyed by customer id, so one customer's messages stay ordered on one partition.
- Each service keeps its own copy of the message contracts it uses; compatibility is checked by contract tests (§7),
  not by a shared library of DTOs.

A small shared module, `platform-starter`, carries infrastructure only: outbox/inbox tables and relay, tracing and
logging configuration, problem-details error handling. No domain types.

## 5. The core flow: buying gold

The trade saga is **orchestrated** by `trading-service`. Orchestration over choreography because the flow has a
real decision with compensation, and one service owning the state machine makes it readable and testable.

```mermaid
sequenceDiagram
    participant C as Client
    participant T as trading-service
    participant L as ledger-service
    participant P as liquidity provider
    C->>T: POST /quotes {XAU, BUY, 10 g}
    T-->>C: quote q1, €812.40, expires in 10 s
    C->>T: POST /orders {q1} + Idempotency-Key
    T->>L: ReserveFunds(order, €812.40)  [outbox]
    L-->>T: FundsReserved  /  ReservationRejected
    T->>P: hedge BUY 10 g (client ref = order id)
    alt filled
        T->>L: BookTrade(order)  [captures hold, posts 4 legs]
        L-->>T: TradeBooked
        T-->>C: order FILLED (event orders.filled)
    else rejected
        T->>L: ReleaseFunds(order)
        T-->>C: order REJECTED
    else timeout / unknown
        T->>P: query by client ref, until known
    end
```

```mermaid
stateDiagram-v2
    [*] --> ACCEPTED: quote valid, customer verified, within limits
    ACCEPTED --> FUNDS_RESERVED
    ACCEPTED --> REJECTED: insufficient balance
    FUNDS_RESERVED --> HEDGED
    FUNDS_RESERVED --> HEDGE_UNKNOWN: timeout
    HEDGE_UNKNOWN --> HEDGED: provider says filled
    HEDGE_UNKNOWN --> RELEASING: provider says not filled
    FUNDS_RESERVED --> RELEASING: provider rejected
    HEDGED --> FILLED: trade booked
    RELEASING --> REJECTED: hold released
```

Key decisions:

- **The hedge is idempotent by order id.** A retried hedge request after a crash returns the original fill
  instead of buying twice.
- **A timeout is not a failure.** `HEDGE_UNKNOWN` is resolved by asking the provider, never by assuming. Releasing
  the customer's money while the house actually bought the metal is the worst outcome in this flow.
- **Price risk on the quote is the house's.** The customer pays the quoted price even if the hedge fills slightly
  differently; the difference is posted to a house P&L account, so the ledger stays balanced.
- **Sells mirror buys**: reserve metal, hedge SELL, book.
- A recovery job resumes orders stuck in a non-final state after a crash, driven by the persisted state machine.

Other flows, shorter:

- **Deposit**: the PSP simulator sends a signed webhook, retried on non-2xx. `payment-service` verifies the
  signature, dedupes by PSP event id, and commands `CreditDeposit` to the ledger.
- **Withdrawal**: hold funds in the ledger → bank payout, exactly once (patterns from idempotent-payouts) →
  capture the hold, or release it on definite failure.
- **Storage fee**: `billing-service` runs daily per business date (ShedLock + `job_runs`), sends `ChargeFee`
  commands with deterministic ids (`fee:{customer}:{date}`), so a re-run cannot charge twice.

## 6. Ledger rules

Carried over from gold-trading-ledger and extended with holds:

- Postings are append-only and sum to zero per asset within each ledger transaction.
- `balance` and `available` are cached columns, updated by guarded atomic `UPDATE`s in account-id order.
  A hold lowers `available`; capture moves the amount from `balance`; release restores `available`.
- Every command carries a command id, stored with a unique constraint: re-delivery returns the original reply.
- House accounts: `house-cash`, `house-metal:{XAU|XAG}`, `house-pnl`, `fees-income`.

## 7. Testing strategy

| Level | Tooling | What it proves |
|---|---|---|
| Unit | JUnit 5, AssertJ | State machines, pricing, fingerprinting |
| Service integration | Testcontainers (PostgreSQL, Kafka, Redis) | Each service's guarantees under concurrency and redelivery |
| Contract | Pact (HTTP and message pacts) | Producer and consumer agree on every command, reply and event |
| System | `system-tests` module, whole stack in Docker Compose, Toxiproxy | The flows end to end, with injected failures |
| Load | Gatling | Throughput and latency of the buy flow; invariants still hold afterwards |

Headline system tests:

- `buyFlowSurvivesALiquidityProviderTimeout` — hedge times out, provider actually filled; order ends `FILLED`,
  nothing released, metal position matches.
- `rejectedHedgeReleasesTheCustomersFunds` — compensation path leaves no trace in available balance.
- `killingTradingServiceMidSagaResumesEveryOrder` — container restarted during a burst of orders; every order
  reaches a final state, none twice.
- `duplicateWebhooksCreditADepositOnce`
- `storageFeeRerunChargesNobodyTwice`
- After every system test: the three invariants from §2.

## 8. Technology

| Choice | Decision |
|---|---|
| Language / framework | Java 21, Spring Boot 4.2, virtual threads enabled |
| Build | Maven multi-module monorepo |
| Data | PostgreSQL 17, Flyway, Spring Data JDBC or `JdbcClient` (JPA only where the existing ledger code uses it) |
| Messaging | Kafka (KRaft), JSON payloads, W3C trace headers |
| Cache / limits | Redis |
| Auth | Keycloak (OIDC); services are OAuth2 resource servers |
| Observability | OpenTelemetry → `grafana/otel-lgtm` (Tempo, Loki, Prometheus, Grafana) with provisioned dashboards |
| Resilience | Resilience4j |
| Local run | Docker Compose: full stack plus simulators |
| Deployment | Helm chart; CI installs it on `kind` and runs a smoke test |
| CI | GitHub Actions: build, unit and integration tests, contract tests, system tests |

Repository layout:

```
bullion-exchange/
├── docs/            design, ADRs, architecture diagrams
├── platform-starter/
├── services/        gateway, customer, price, trading, ledger, payment, billing, notification
├── simulators/      liquidity-provider, psp-bank, market-data (small Spring Boot apps with failure scripting)
├── system-tests/
├── load-tests/
├── deploy/          docker-compose.yml, helm/
└── README.md
```

## 9. Milestones

Each milestone ends with green CI, an updated README, and a push.

1. **Walking skeleton** — `platform-starter` (outbox, inbox, tracing), `price-service`, `ledger-service`,
   `trading-service` with the happy-path buy, market-data and LP simulators, Compose, one trace in Grafana.
2. **The saga for real** — full order state machine, hedge timeout and rejection, compensation, recovery job,
   sells, Toxiproxy system tests, invariant checker.
3. **Money in and out** — `payment-service`: deposit webhooks, withdrawals with exactly-once payouts.
4. **Around the core** — `billing-service`, `notification-service`, `customer-service` with verification and limits.
5. **Production shape** — gateway with Keycloak and rate limits, Pact contracts, Helm on `kind` in CI, Gatling run
   with published results, dashboards, ADRs, final README.

Milestones 1 and 2 are the heart of the project; if time runs out after them, it is already worth publishing.

## 10. Left to the builder

- Exact topic names, table schemas and API paths, following the conventions of the existing repositories.
- Spread, fee rate, quote validity and limit values (configurable; sensible defaults).
- Whether `ledger-service` keeps JPA from gold-trading-ledger or moves to `JdbcClient` throughout.
- Simulator failure scripting API.
