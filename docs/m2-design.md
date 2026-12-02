# Milestone 2 — the saga for real

Status: draft for review · 2026-12-02 · extends [design.md](design.md) §5, §7 and §9

## 1. Intent

Milestone 1 proved the happy path: a buy flows from trading-service through ledger-service and the liquidity
provider (LP) and back, as one trace. Milestone 2 makes that flow **correct under failure** and adds **sells**:

- the LP rejects a hedge, answers too slowly, or is unreachable;
- trading-service crashes at any point of an order;
- every order still ends exactly once, in `FILLED` or `REJECTED`, with the customer's money and metal right and
  the house's position matching what it actually holds at the LP.

This is the heart of the project (design.md §9): if time ran out after this milestone, it would already be worth
publishing. A reviewer should find a test for every failure the README claims to survive, run against the real
stack.

## 2. Goals, non-goals, anti-goals

**Goals**

- A persisted order state machine where a timeout is never mistaken for a failure (§4).
- Compensation: a definitively rejected or expired hedge releases the customer's hold.
- Recovery: an order stuck in any non-final state — after a crash, a lost reply, an unreachable LP — is resumed
  from its saved state by a job that is safe to run on every instance (§6).
- Sells, mirroring buys, with metal holds.
- The LP booked as a counterparty in the ledger, so the house's position is visible and the quote-versus-hedge
  difference lands in a house P&L account (§7).
- A `system-tests` module that drives the whole Compose stack with injected faults (Toxiproxy, LP fault scripting,
  container kill), checking the platform-wide invariants after every test (§9).

**Non-goals**

- Payments, storage fees, notifications, customer verification, auth (milestones 3–5).
- Several LPs, partial fills, routing.
- Customer-initiated cancellation of an order in flight.
- Load testing (milestone 5).

**Anti-goals** — it fails even if it works when:

- a customer's funds are released while the house actually hedged (house left with an open position), or a
  customer is filled while the house never hedged;
- any order is hedged or booked twice;
- an order can stay in a non-final state forever without anything retrying it or anyone being able to see it;
- the system tests are slow or flaky enough that someone would switch them off (target: the job finishes in under
  10 minutes; no fixed sleeps, only bounded waits on observable state).

## 3. Approaches considered

| | Approach | Verdict |
|---|---|---|
| Saga control | **Orchestration in trading-service, persisted states, plus a recovery job** | Chosen. One service owns the decision; every state is resumable. |
| | Choreography (services react to each other's events) | Rejected in design.md §5: the release decision has no single owner. |
| | Hedge first, reserve after | Rejected: the house would take positions for customers who cannot pay, and need a reverse trade at the LP to undo them. |
| Unknown hedge outcome | **Look the order up at the LP by client reference; if the LP never saw it, re-send it while it is still valid; the LP rejects anything past its validity** | Chosen. Every path ends in an answer the LP gave, never in a guess. |
| | Release after a timeout | Rejected: releases funds when the house may have bought the metal (anti-goal 1). |
| | Re-send blindly until it answers | Rejected alone: no end date. An order whose LP is down for a day would be filled a day late at a different price. Hedge validity bounds it. |
| Proving it | **Service-level tests for every transition, plus whole-stack system tests for the headline failures** | Chosen (design.md §7). |
| | Service-level only | Rejected: cannot show a crash mid-saga or a real network timeout. |

## 4. Order state machine

```mermaid
stateDiagram-v2
    [*] --> ACCEPTED: quote valid, Idempotency-Key new
    ACCEPTED --> FUNDS_RESERVED: FundsReserved
    ACCEPTED --> REJECTED: ReservationRejected
    FUNDS_RESERVED --> HEDGING: saved before calling the LP
    HEDGING --> HEDGED: LP confirms a fill (verified)
    HEDGING --> RELEASING: LP definitively rejects
    HEDGING --> HEDGE_UNKNOWN: timeout, connection error, 5xx, unverifiable answer
    HEDGE_UNKNOWN --> HEDGED: lookup finds the fill
    HEDGE_UNKNOWN --> RELEASING: lookup finds a rejection, or not found after validity
    HEDGE_UNKNOWN --> HEDGING: not found while still valid (re-send)
    HEDGED --> FILLED: TradeBooked
    RELEASING --> REJECTED: FundsReleased
```

Rules:

- **`HEDGING` is committed before the LP is called.** After a crash, `FUNDS_RESERVED` means "never asked the LP",
  `HEDGING`/`HEDGE_UNKNOWN` mean "may have asked — find out before anything else".
- **Every transition is a guarded `UPDATE … WHERE status = :from`**, as in milestone 1. A late, duplicate or racing
  reply or recovery attempt changes nothing.
- **Every transition that needs another service writes its command to the outbox in the same transaction**:
  `HEDGED` + `BookTrade`, `RELEASING` + `ReleaseFunds`, `FILLED` + `OrderFilled`, `REJECTED` + `OrderRejected`.
- **No database transaction is open during an LP call.**
- Rejection reasons on the order and in `OrderRejected`: `INSUFFICIENT_FUNDS`, `HEDGE_REJECTED`, `HEDGE_EXPIRED`.

## 5. Talking to the liquidity provider

**Hedge validity.** Every hedge request carries `validUntil` = order acceptance time + `trading.hedge.validity`
(default 30 s). The LP rejects (status `REJECTED`, reason `EXPIRED`) any request it processes after that instant,
including a delayed original arriving late. This is what makes "not found" a definitive answer once the validity has
passed: nothing can fill afterwards.

**Classifying an answer** to `POST /v1/orders`:

| LP answer | Meaning |
|---|---|
| 2xx, `status: FILLED`, and `clientRef`, `metal`, `side`, `grams` all match the order | Filled → `HEDGED` |
| 2xx, `status: REJECTED` | Definitive rejection → `RELEASING` (reason `HEDGE_EXPIRED` if the LP says `EXPIRED`, else `HEDGE_REJECTED`) |
| 400 or 422 | Definitive rejection (the LP refused the request itself) → `RELEASING` |
| Timeout, connection error, 5xx, 404, 408, 429, a 2xx that is unreadable or does not match the order | Unknown → `HEDGE_UNKNOWN` |

**Resolving `HEDGE_UNKNOWN`** (done by the recovery job, §6): `GET /v1/orders/{clientRef}`

- found, `FILLED` (and it matches) → `HEDGED`;
- found, `REJECTED` → `RELEASING`;
- 404 and `validUntil` still in the future → back to `HEDGING` and re-send the same request (same `clientRef`,
  same `validUntil` — the LP deduplicates on `clientRef`);
- 404 and `validUntil` has passed → `RELEASING` with `HEDGE_EXPIRED`;
- the lookup itself fails → stay `HEDGE_UNKNOWN`, try again later.

**The LP simulator gains:**

- `validUntil` on `POST /v1/orders` and the `EXPIRED` rejection;
- `GET /v1/orders/{clientRef}` → the order or 404;
- `GET /v1/positions` → per metal, the net grams the house bought from it and the net EUR the house owes it
  (for the invariant checker);
- fault scripting for business-level faults: `POST /admin/faults` with `{"rejectNext": n}` (the next n orders are
  rejected) and `DELETE /admin/faults`. Network-level faults (slow answers, unreachable) come from Toxiproxy, not
  from the simulator.

## 6. Recovery job (trading-service)

- Orders get `next_attempt_at` and `attempts` columns. Every transition sets `next_attempt_at = now + trading.recovery.stuck-after`
  (default 5 s; longer than the LP read timeout, so the job does not normally overlap a live saga step).
- `OrderRecovery` runs every `trading.recovery.interval` (default 1 s) on every instance. In one transaction it
  claims a batch: `SELECT … WHERE status NOT IN ('FILLED','REJECTED') AND next_attempt_at <= now ORDER BY
  next_attempt_at LIMIT 20 FOR UPDATE SKIP LOCKED`, and for each sets `attempts = attempts + 1` and
  `next_attempt_at = now + backoff(attempts)` (exponential, 1 s doubling to 60 s). Then, outside that transaction,
  it resumes each order:

| Stuck in | Action |
|---|---|
| `ACCEPTED` | Append `ReserveFunds` again (new message id; the ledger answers by order, since the review fixes) |
| `FUNDS_RESERVED` | Run the hedge step |
| `HEDGING`, `HEDGE_UNKNOWN` | Resolve via lookup (§5) |
| `HEDGED` | Append `BookTrade` again |
| `RELEASING` | Append `ReleaseFunds` again |

- A recovery attempt and a live reply racing on the same order are harmless: both go through guarded transitions,
  and the ledger and LP are idempotent by order.
- An order that has been non-final for longer than `trading.recovery.alert-after` (default 2 min) is counted in a
  gauge `trading.orders.stuck` tagged by status, and logged at WARN once per attempt.

## 7. Ledger changes

**Holds on any asset.** `ReserveFunds(orderId, customerId, asset, amount)` — `asset` is `EUR` for a buy (the quote
total) and the metal for a sell (the grams). Reply reasons unchanged (`INSUFFICIENT_FUNDS` covers metal too).

**Rejections are remembered per order** (my call, from the builder check). In milestone 1 a rejected reservation
writes nothing, so a `ReserveFunds` re-sent by the recovery job would be judged again against the customer's
balance *now* — and if another order's funds were released in between, it would succeed and leave funds held
forever for an order trading-service has already rejected. So a rejection is recorded as a hold row with status
`REJECTED` (it moves no balance), and any later `ReserveFunds` for that order answers from the stored outcome:
`HELD`/`CAPTURED`/`RELEASED` → `FundsReserved` with the original hold id, `REJECTED` → `ReservationRejected` again.
The `holds.status` check gains `REJECTED` in `V2`.

**Release.** `ReleaseFunds(orderId, customerId)` → hold `HELD → RELEASED`, available balance restored, reply
`FundsReleased(orderId)`. Idempotent: an already-released hold, or no hold at all, also answers `FundsReleased`.
A captured hold cannot be released; that is a saga bug, so the command fails and goes to the dead-letter topic.

**Booking with the LP as counterparty.** `BookTrade(orderId, customerId, side, metal, grams, amountEur,
hedgePricePerGram)`. With quote total `T`, grams `g` and hedge cost `C = round(hedgePricePerGram × g, 2)`:

| Account | BUY | SELL |
|---|---|---|
| customer EUR | −T (balance only; available was taken by the hold) | +T |
| LP EUR | +C | −C |
| house P&L EUR | +(T − C) | +(C − T) |
| customer metal | +g | −g (balance only; available was taken by the hold) |
| LP metal | −g | +g |

Each asset still sums to zero. The old `HOUSE` metal accounts are no longer touched; the LP accounts are the
house's position: the ledger's LP metal balance must equal minus the LP simulator's reported position, and the LP
EUR balance must equal what the simulator says the house owes. New accounts are seeded by a `V2` migration
(owners `LP` and `HOUSE-PNL`, type `HOUSE`); `ledger_transactions.type` gains `SELL`. Milestone 1's `V1` is
published, so it is not edited.

## 8. trading-service changes

- **Sells**: quotes accept `SELL` (pricing already exists); a sell order reserves the metal (`asset` = metal,
  `amount` = grams), hedges `SELL`, books `SELL`.
- `V2` migration: `next_attempt_at`, `attempts`, `hedge_valid_until`, `reject_reason` on `orders`.
- The saga steps of §4 and the recovery job of §6. The hedge step is one method used by both the reply listener and
  the recovery job.
- `GET /orders/{id}` shows `rejectReason` for rejected orders.

## 9. System tests

A `system-tests` Maven module, built only with `-Psystem-tests` so that `mvn verify` stays fast. It starts the
stack itself with Testcontainers' `ComposeContainer` from `deploy/docker-compose.yml` plus an override
`deploy/docker-compose.faults.yml` that adds Toxiproxy and routes trading-service → LP through it. Jars must be
built first (`mvn -DskipTests package`); `make system-test` does both.

Headline tests:

| Test | Fault | Proves |
|---|---|---|
| `buyFlowSurvivesALiquidityProviderTimeout` | Toxiproxy delays LP responses beyond the read timeout; the LP still fills | Order ends `FILLED` via lookup; nothing released; position matches |
| `rejectedHedgeReleasesTheCustomersFunds` | LP scripted to reject the next order | Order `REJECTED` (`HEDGE_REJECTED`); customer's available EUR back to the full balance; no metal moved |
| `hedgeThatNeverArrivedIsSentAgainWhileValid` | Toxiproxy drops requests to the LP for a few seconds, then recovers | Lookup says not found → re-sent → `FILLED`, exactly one fill at the LP |
| `hedgeUnreachablePastItsValidityIsReleased` | LP unreachable for longer than the hedge validity | Order `REJECTED` (`HEDGE_EXPIRED`); funds released; LP shows no fill even after it is reachable again |
| `killingTradingServiceMidSagaResumesEveryOrder` | 30 orders from 10 customers in a burst; trading-service killed (SIGKILL) part-way and restarted | Every order final; LP fills = `FILLED` orders; no customer charged twice |
| `sellAfterBuyReturnsEurosForMetal` | none | Sell path end to end; P&L and LP accounts move as §7 says |

After every system test, an invariant checker reads the ledger database and the LP simulator:

1. every asset's postings sum to zero;
2. every balance equals the sum of its postings;
3. every customer's available balance equals balance minus held amounts;
4. per metal, ledger LP balance + LP simulator position = 0, and the ledger LP EUR balance equals what the
   simulator says the house owes;
5. no order is left non-final (within a bounded wait);
6. no hold is still `HELD` for an order that is final in trading-service (catches funds stranded by a late or
   re-sent reservation — invariants 1–5 cannot see that).

CI gains a third job, `system-tests`, after the unit/integration job, running `make system-test`.

## 10. What changes where

| Area | Change |
|---|---|
| liquidity-provider-simulator | `validUntil` + `EXPIRED`, lookup, positions, fault scripting |
| ledger-service | asset holds, remembered rejections, `ReleaseFunds`, LP-counterparty booking with P&L, sells, `V2` migration |
| trading-service | full state machine, LP answer classification, `HEDGE_UNKNOWN` resolution, recovery job, stuck gauge, sells, `V2` migration |
| system-tests (new) | Compose + Toxiproxy harness, six headline tests, invariant checker |
| deploy, CI, README | faults override, `make system-test`, third CI job, README failure table and roadmap |

## 11. Left to the builder

- Exact backoff curve, batch size and default timings within the bounds above.
- A small clock-skew margin when comparing `validUntil` across services, and how the LP simulator rounds the EUR
  it reports as owed (it must match §7's per-fill `round(price × grams, 2)`).
- Toxiproxy client library and how the harness waits for the stack to be healthy.
- Names of new message fields beyond those fixed here, metric tags, and log wording.
- How the system tests pick customer ids and seed deposits (through the ledger's deposit API).
- Whether `ReserveFunds` keeps its name with the new `asset` field or is renamed — either is fine; both sides are
  in this repository.
