# bullion-exchange

[![CI](https://github.com/Mojtaba98mz/bullion-exchange/actions/workflows/ci.yml/badge.svg)](https://github.com/Mojtaba98mz/bullion-exchange/actions/workflows/ci.yml)

A retail precious-metals platform built as a small system of services: customers deposit euros, buy and sell gold
at a quoted price, and every order ends exactly once — with the money, the metal and the house's position right —
when the liquidity provider rejects, stalls or disappears, or a service is killed halfway through.

Java 21 · Spring Boot 4.2 · PostgreSQL · Kafka · Redis · Resilience4j · OpenTelemetry · Grafana · Testcontainers

> Five earlier repositories each prove one pattern in isolation —
> [idempotent payouts](https://github.com/Mojtaba98mz/idempotent-payouts),
> [a double-entry ledger](https://github.com/Mojtaba98mz/gold-trading-ledger),
> [a resilient price feed](https://github.com/Mojtaba98mz/resilient-price-feed),
> [tracing across Kafka](https://github.com/Mojtaba98mz/kafka-tracing-demo),
> [exactly-once scheduling](https://github.com/Mojtaba98mz/exactly-once-scheduler).
> This one makes them work together. The design is in [docs/design.md](docs/design.md) and
> [docs/m2-design.md](docs/m2-design.md).

**Status: milestone 2 of 5 (the saga for real).** Buys and sells survive LP failures and crashes, proven by
whole-stack tests with injected faults. Money in and out (payment-service) is next.

## What it survives

Each row is a test in `system-tests`, run against the real Compose stack with Toxiproxy between trading-service and
the liquidity provider. After every test, six invariants are checked against the databases and the LP: every asset
sums to zero, every balance equals its postings, available = balance − holds, the ledger's LP accounts match what
the LP says the house holds and owes, no order is left in flight, and no funds stay held for a finished order.

| Fault | Outcome |
|---|---|
| LP fills, but its answer arrives after the 2 s timeout | Order `HEDGE_UNKNOWN` → recovery looks it up → `FILLED`; nothing released |
| LP rejects the hedge | Hold released, order `REJECTED` (`HEDGE_REJECTED`), customer's funds fully available |
| Request never reaches the LP; network back within the hedge's validity | Lookup says "never seen" → the same request is sent again → `FILLED`, one fill at the LP |
| LP unreachable past the hedge's validity | Nothing can fill any more → hold released, `REJECTED` (`HEDGE_EXPIRED`) |
| trading-service killed (SIGKILL) with ≥ 10 of 30 orders in flight | Every order ends exactly once; LP fills = filled orders; every customer charged exactly for their fills; most in-flight orders are carried to `FILLED` after the restart |

The crash recovery relies on static Kafka group membership (`group.instance.id`, set in the system-test overlay):
without it a restarted instance waits out the dead member's 45 s session before it gets its partitions back, and
every order queued behind the crash expires (safely, as `HEDGE_EXPIRED`) instead of filling.

## Architecture

```mermaid
flowchart LR
    C[Client] --> TR[trading-service]
    C --> LE[ledger-service]
    MD1[[market data<br/>primary]] --> PR[price-service]
    MD2[[market data<br/>secondary]] -.fallback.-> PR
    PR -- prices.ticks --> K[(Kafka)]
    K -- prices.ticks --> TR
    TR -- ledger.commands --> K
    K -- ledger.commands --> LE
    LE -- ledger.replies --> K
    K -- ledger.replies --> TR
    TR -- hedge --> LP[[liquidity provider]]
    TR -- trading.events --> K
```

| Service | Owns | Built on |
|---|---|---|
| `price-service` | Spot prices from two providers with retries, circuit breakers and fallback; publishes per-gram ticks | resilient-price-feed |
| `trading-service` | Quotes, orders, the trade saga, hedging at the LP, the recovery job | new |
| `ledger-service` | Accounts, holds, double-entry postings with the LP as counterparty — the source of truth for money and metal | gold-trading-ledger |
| `platform-starter` | Transactional outbox, inbox, trace propagation, Kafka error handling. No domain types | — |
| `simulators/*` | Market data APIs and a liquidity provider, standing in for outside parties | — |

Each service owns its database. Writes across services go through Kafka only: every producer writes to an
**outbox** in the same transaction as its change, every consumer records message ids in an **inbox** in the same
transaction as its effect. Delivery is at least once; the effect happens once.

## Buying gold

```mermaid
sequenceDiagram
    participant C as Client
    participant T as trading-service
    participant L as ledger-service
    participant P as liquidity provider
    C->>T: POST /quotes {XAU, BUY, 10 g}
    T-->>C: quote, EUR 969.30, valid 10 s
    C->>T: POST /orders {quoteId} + Idempotency-Key
    T-->>C: 202 ACCEPTED
    T->>L: ReserveFunds  (outbox → Kafka)
    L-->>T: FundsReserved (hold on EUR 969.30)
    T->>P: hedge BUY 10 g, clientRef = order id
    P-->>T: filled
    T->>L: BookTrade
    L-->>T: TradeBooked (hold captured, 4 postings)
    Note over T: order FILLED, OrderFilled event
```

Every order follows this state machine; every transition is a guarded `UPDATE … WHERE status = :from`, and every
transition that needs another service writes that command to the outbox in the same transaction:

```mermaid
stateDiagram-v2
    [*] --> ACCEPTED
    ACCEPTED --> FUNDS_RESERVED: FundsReserved
    ACCEPTED --> REJECTED: ReservationRejected
    FUNDS_RESERVED --> HEDGING: saved before calling the LP
    HEDGING --> HEDGED: verified fill
    HEDGING --> RELEASING: definitive rejection
    HEDGING --> HEDGE_UNKNOWN: timeout, 5xx, unverifiable answer
    HEDGE_UNKNOWN --> HEDGED: lookup finds the fill
    HEDGE_UNKNOWN --> HEDGING: not found, still valid (re-send)
    HEDGE_UNKNOWN --> RELEASING: rejected, or not found after validity
    HEDGED --> FILLED: TradeBooked
    RELEASING --> REJECTED: FundsReleased
```

A trade is booked against the LP: the customer's euros go to the LP (the hedge cost) and to house P&L (the
difference between quote and hedge); the metal comes from the LP. So the ledger's LP accounts *are* the house's
position, and they are reconciled against the LP after every system test.

Design points worth a look:

- **Quotes never call another service.** trading-service prices them from its own cache of `prices.ticks`, and
  refuses to quote (`503`) when the newest tick is older than 5 seconds. price-service publishes only fresh prices,
  never the stale fallback, so an upstream outage stops trading instead of trading on an old price.
- **Holds, not optimistic locks.** Reserving funds is one guarded `UPDATE … WHERE available >= :amount`; concurrent
  orders queue on the row lock instead of failing and retrying.
- **A timeout is never a failure.** `HEDGING` is committed before the LP is called; an unknown outcome is settled by
  asking the LP, and funds are released only on a definitive answer. Every hedge carries a validity (`validUntil`);
  the LP refuses anything later, which is what makes "never seen" final once it has passed.
- **A recovery job resumes every stuck order** from its saved state — after a crash, a lost reply, an unreachable LP —
  claiming disjoint batches with `FOR UPDATE SKIP LOCKED`, so it runs safely on every instance. A gauge
  (`trading.orders.stuck`) counts orders that stay in flight too long.
- **No transaction is open during the hedge call.** A slow liquidity provider cannot hold a database connection.
- **The hedge is idempotent by order id**, so a retried hedge cannot buy twice. The ledger is idempotent by order
  too: a command re-sent under a new message id gets the original answer.
- **Failures are sorted, not just retried.** A listener whose database is briefly down retries with backoff until
  it works; a message that can never work goes to `<topic>.DLT` and the partition moves on.
- **One trace per order.** The outbox stores the trace context of the request that wrote each message, and the
  relay publishes inside it — so the Kafka hops show up under the original HTTP request instead of under a
  scheduler thread.

## Run it

Requirements: Java 21, Maven, Docker, `curl` and `jq`.

```bash
make up           # builds the jars, starts infrastructure, simulators, services and Grafana
make smoke        # buys 1 g of gold end to end and checks balances and the trace
make down
make system-test  # whole stack with Toxiproxy and injected faults (starts and removes its own stack, ~5 min)
```

By hand:

```bash
curl -X POST localhost:8082/api/v1/customers/alice/deposits \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: dep-1' -d '{"amountEur": 1000.00}'

curl -X POST localhost:8083/api/v1/customers/alice/quotes \
  -H 'Content-Type: application/json' -d '{"metal": "XAU", "side": "BUY", "grams": 2.5}'

curl -i -X POST localhost:8083/api/v1/customers/alice/orders \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: order-1' -d '{"quoteId": "<quoteId>"}'
# the X-Trace-Id response header is the trace to open in Grafana

curl localhost:8083/api/v1/customers/alice/orders/<orderId>
curl localhost:8082/api/v1/customers/alice/balances
```

Open Grafana at <http://localhost:3000> → Explore → Tempo, and paste the trace id. One order is one trace, across
both services and every Kafka hop (captured from `make smoke`):

```
http post /api/v1/customers/{customerId}/orders      trading-service
└── outbox publish ReserveFunds                      trading-service
    └── ledger.commands send                         trading-service
        └── ledger.commands process                  ledger-service
            └── outbox publish FundsReserved         ledger-service
                └── ledger.replies send              ledger-service
                    └── ledger.replies process       trading-service
                        ├── http post                trading-service   (hedge at the liquidity provider)
                        └── outbox publish BookTrade trading-service
                            └── ledger.commands send → process → outbox publish TradeBooked
                                → ledger.replies send → process → outbox publish OrderFilled
                                → trading.events send
```

The `outbox publish` spans are where the relay picks the message up — possibly on another thread, after the
request has long returned — and they still sit under the request that wrote the message.

## Tests

`make test` runs everything against real PostgreSQL, Kafka and Redis (Testcontainers); external APIs are WireMock.
After every ledger test, three invariants are asserted: every asset's postings sum to zero, every balance equals
its postings, and every customer's available balance equals balance minus held funds.

| Test | Proves |
|---|---|
| `OutboxConcurrencyIntegrationTest#concurrentRelaysPublishEveryMessageExactlyOnce` | Four relays racing over 200 rows publish each exactly once |
| `OutboxTracingIntegrationTest#consumerSeesTheTraceOfTheRequestThatWroteTheMessage` | The Kafka record carries the original request's trace, not the relay's |
| `LedgerCommandsIntegrationTest#concurrentReservationsNeverExceedAvailableFunds` | 20 simultaneous EUR 100 reservations against EUR 1,000 → exactly 10 succeed |
| `LedgerCommandsIntegrationTest#redeliveredCommandIsAppliedAndAnsweredOnce` | The same command delivered three times → one hold, one reply |
| `LedgerCommandsIntegrationTest#unreadableCommandIsSkippedAndTheNextOneIsProcessed` | A poison message cannot block its partition |
| `BuyFlowIntegrationTest#acceptedOrderReservesFundsHedgesAndBooks` | The whole saga, with the test playing the ledger |
| `BuyFlowIntegrationTest#duplicateFundsReservedHedgesOnce` | A duplicated reply cannot hedge twice |
| `LiquidityProviderClientTest` | Every kind of LP answer is classified as filled, rejected or unknown; the client never throws |
| `RecoveryIntegrationTest#hedgeNotFoundAfterItsValidityIsReleasedAsExpired` | "Never seen" becomes final only after the hedge's validity |
| `RecoveryIntegrationTest#concurrentClaimsNeverReturnTheSameOrderTwice` | Four instances recovering at once claim each order once |
| `HoldLifecycleIntegrationTest#rejectedReservationIsRememberedForTheOrder` | A re-sent reservation cannot succeed after a rejection |
| `CounterpartyBookingIntegrationTest#sellReturnsEurosForMetal` | Sells book against the LP and P&L, and every asset still sums to zero |
| `OrderApiIntegrationTest#aQuoteCanBeOrderedOnlyOnce` | Two orders for one quote under different keys → `409` |
| `PriceTickPublisherIntegrationTest#publishesNoTickWhenOnlyAStalePriceIsAvailable` | No ticks during an outage, so nobody trades on an old price |

CI runs three jobs: these tests, `deploy/smoke.sh` against the real stack, and `make system-test`.

## Roadmap

1. ~~Walking skeleton~~
2. ~~The saga for real~~ — this milestone: hedge timeouts resolved by asking the LP, compensation, crash recovery,
   sells, the LP as counterparty with house P&L, Toxiproxy fault-injection tests.
3. **Money in and out** — payment-service: deposit webhooks and withdrawals with exactly-once payouts.
4. **Around the core** — daily storage fees, notifications, customer verification and limits.
5. **Production shape** — gateway with Keycloak, contract tests, Helm on `kind` in CI, load tests, dashboards, ADRs.

---

**Mojtaba Zamandi** — Senior Java Backend Engineer · [LinkedIn](https://www.linkedin.com/in/mojtaba-zamandi)
