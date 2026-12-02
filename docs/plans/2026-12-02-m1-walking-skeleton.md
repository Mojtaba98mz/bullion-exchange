# M1 Walking Skeleton Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A customer can deposit euros, get a quote and buy gold; the buy flows through trading-service →
ledger-service → liquidity provider → ledger-service over Kafka, and shows up as one trace in Grafana.

**Architecture:** Maven monorepo. A `platform-starter` library gives every service a transactional outbox (with
trace context carried through it), an inbox for deduplication, and tracing defaults. `price-service` publishes
per-gram price ticks; `trading-service` prices quotes from those ticks and orchestrates the happy-path buy;
`ledger-service` holds balances, holds and postings. Two simulators stand in for market data and the liquidity
provider. Docker Compose runs everything plus `grafana/otel-lgtm`.

**Tech Stack:** Java 21, Spring Boot 4.2.0 (Spring Framework 7, Jackson 3, Spring Kafka 4.2), PostgreSQL 17,
Kafka 4.4 (KRaft), Redis 8, Resilience4j 2.4.0, Testcontainers 2.0.5, WireMock 3.13.2, OpenTelemetry.

**Spec:** `docs/design.md` (milestone 1 in §9; flow in §5; rules in §4 and §6)

## Global Constraints

- groupId `io.github.mojtaba98mz`, root artifactId `bullion-exchange`, version `0.1.0-SNAPSHOT`; packages `io.github.mojtaba98mz.bullion.<module>`.
- Parent `org.springframework.boot:spring-boot-starter-parent:4.2.0`; `java.version` 21; virtual threads on in every app.
- Boot 4 modular starters: `spring-boot-starter-webmvc`, `-jdbc`, `-kafka`, `-flyway`, `-data-redis`, `-restclient`, `-opentelemetry`, `-actuator`, `-validation`; tests use `spring-boot-starter-test` plus the matching `-test` starters where needed.
- Jackson 3: inject `tools.jackson.databind.json.JsonMapper`; its exceptions are unchecked. Do not add Jackson 2.
- Testcontainers 2 artifacts: `org.testcontainers:testcontainers-postgresql`, `-kafka`, `-junit-jupiter` (versions from the Boot BOM). Images in tests: `postgres:17-alpine`, `apache/kafka:4.4.0`, `redis:8.4`.
- Data access with `JdbcClient` everywhere (no JPA). Schema by Flyway; every service sets `spring.flyway.locations: classpath:db/migration,classpath:db/platform`.
- Money: `NUMERIC(18,2)` / scale 2, `RoundingMode.HALF_UP`. Grams: `NUMERIC(18,4)` / scale 4. Ledger balances `NUMERIC(24,8)`. Currency is always `EUR`.
- Kafka records: key = customer id (metal for price ticks), value = JSON string, headers `message-id` (UUID) and `message-type` (simple record name). Producers with a database publish only through the outbox.
- Topics: `prices.ticks` (3 partitions), `ledger.commands` (6), `ledger.replies` (6), `trading.events` (6). The service that owns a topic declares its `NewTopic` bean.
- Ports: price-service 8081, ledger-service 8082, trading-service 8083, market-data simulators 9001/9002, liquidity-provider simulator 9003, Grafana 3000, OTLP 4318.
- Tracing: `management.tracing.sampling.probability: 1.0`, `management.opentelemetry.tracing.export.otlp.endpoint`, `spring.kafka.template.observation-enabled: true`, `spring.kafka.listener.observation-enabled: true`. Tests disable OTLP export (`management.tracing.export.enabled=false`, `management.otlp.metrics.export.enabled=false`) unless the test is about tracing.
- Every ledger-service integration test ends by asserting the ledger invariants defined in Task 5.
- Commit after each task with a conventional-commit message ending in `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Do not push.

## Review Focus

1. **Grams with too many decimals, zero or negative** — a quote for `0.00001` g or `-1` g must be a `400` problem response, never a zero-priced order. (Task 6 `quoteRejectsNonPositiveOrOverPreciseGrams`)
2. **Poison messages** — an unknown `message-type` or malformed JSON on `ledger.commands` must be skipped after bounded retries while later commands still get processed. (Task 5 `unreadableCommandIsSkippedAndTheNextOneIsProcessed`)
3. **Ordering someone else's quote** — must be `404`, indistinguishable from a missing quote. (Task 7 `cannotOrderAnotherCustomersQuote`)
4. **One quote, two orders** — a second order for the same quote under a different Idempotency-Key must be `409`, not a second purchase. (Task 7 `aQuoteCanBeOrderedOnlyOnce`)
5. **Idempotency-Key reused for a different quote** — must be `422`, not silently return the first order. (Task 7 `sameKeyForADifferentQuoteIsRejected`)

---

## File structure

```
bullion-exchange/
├── pom.xml                       root: parent, modules, dependency management (resilience4j, wiremock)
├── LICENSE  .gitignore  README.md  Makefile
├── .github/workflows/ci.yml
├── docs/design.md  docs/plans/…
├── platform-starter/             outbox, inbox, messaging helpers, tracing auto-configuration
├── simulators/market-data-simulator/
├── simulators/liquidity-provider-simulator/
├── services/price-service/
├── services/ledger-service/
├── services/trading-service/
└── deploy/  docker-compose.yml  Dockerfile  postgres-init.sql  smoke.sh
```

---

### Task 1: Repository and platform-starter outbox/inbox

**Files:**
- Create: `pom.xml`, `.gitignore` (copy `../gold-trading-ledger/.gitignore`), `LICENSE` (copy `../gold-trading-ledger/LICENSE`), `README.md` (title + one paragraph + "work in progress"; finished in Task 8)
- Create: `platform-starter/pom.xml`
- Create: `platform-starter/src/main/java/io/github/mojtaba98mz/bullion/platform/PlatformAutoConfiguration.java`
- Create: `.../platform/outbox/OutboxWriter.java`, `.../platform/outbox/OutboxRelay.java`, `.../platform/outbox/OutboxProperties.java`
- Create: `.../platform/inbox/InboxGuard.java`
- Create: `.../platform/messaging/PlatformHeaders.java`, `.../platform/messaging/IncomingMessage.java`
- Create: `platform-starter/src/main/resources/db/platform/V0_1__outbox_inbox.sql`
- Create: `platform-starter/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- Test: `platform-starter/src/test/java/.../platform/OutboxIntegrationTest.java`, `.../platform/InboxGuardIntegrationTest.java`, `.../platform/TestApplication.java`, `.../platform/Concurrently.java` (copy from gold-trading-ledger, repackage)

**Interfaces:**
- Produces:
  - `OutboxWriter.append(String topic, String key, String type, Object payload): UUID` — `@Transactional(propagation = MANDATORY)`; serialises with `JsonMapper`; returns the message id.
  - `OutboxRelay.publishPending(): int` — `@Scheduled(fixedDelayString = "${platform.outbox.poll-interval-ms:200}")`; claims up to `platform.outbox.batch-size` (default 100) rows with `FOR UPDATE SKIP LOCKED` ordered by `created_at`, sends each with headers `message-id`/`message-type`, waits for the ack (10 s), sets `published_at`; on failure the batch rolls back and is retried next run.
  - `InboxGuard.firstDelivery(String consumer, UUID messageId): boolean` — `@Transactional(propagation = MANDATORY)`; `INSERT … ON CONFLICT DO NOTHING`, true when the row was inserted.
  - `IncomingMessage(UUID id, String type, String key, String payload)` with `static IncomingMessage from(ConsumerRecord<String, String> record)`; throws `IllegalArgumentException` when either header is missing.
  - `PlatformHeaders.MESSAGE_ID = "message-id"`, `PlatformHeaders.MESSAGE_TYPE = "message-type"`.
  - A `CommonErrorHandler` bean: `DefaultErrorHandler` with `FixedBackOff(500, 2)`, logging the record's topic/offset/message-id when it gives up.
  - `PlatformAutoConfiguration` is `@AutoConfiguration` + `@EnableScheduling` + `@EnableConfigurationProperties(OutboxProperties.class)`.

Schema (`V0_1__outbox_inbox.sql`):

```sql
CREATE TABLE outbox_messages (
    id            UUID PRIMARY KEY,
    topic         VARCHAR(128) NOT NULL,
    message_key   VARCHAR(128) NOT NULL,
    message_type  VARCHAR(64)  NOT NULL,
    payload       TEXT         NOT NULL,
    trace_context TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ
);
CREATE INDEX ix_outbox_unpublished ON outbox_messages (created_at) WHERE published_at IS NULL;

CREATE TABLE inbox_messages (
    consumer    VARCHAR(64) NOT NULL,
    message_id  UUID        NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, message_id)
);
```

- [ ] **Step 1: Write root `pom.xml`** — packaging `pom`, modules `platform-starter` only for now (later tasks add theirs), `dependencyManagement` for `platform-starter` (project version), `io.github.resilience4j:resilience4j-bom:2.4.0` (import), `org.wiremock:wiremock-standalone:3.13.2`. `platform-starter/pom.xml` depends on `spring-boot-starter-jdbc`, `-kafka`, `-flyway`, `org.flywaydb:flyway-database-postgresql`, `-jackson`, `-opentelemetry`, `-webmvc`; runtime `org.postgresql:postgresql`; test deps per Global Constraints plus `org.awaitility:awaitility`. No `spring-boot-maven-plugin` in the starter.

- [ ] **Step 2: Write the failing tests.** `TestApplication` is a `@SpringBootApplication` in the test sources. Tests run against Testcontainers PostgreSQL + Kafka, with a plain `KafkaConsumer<String,String>` subscribed to a per-test topic.

```java
@Test void appendedMessageIsPublishedWithItsIdAndType()
    // in a TransactionTemplate: id = outbox.append("t1", "alice", "Ping", new Ping("hello"))
    // await one record on t1: key "alice", value {"text":"hello"},
    //   header message-id == id.toString(), header message-type == "Ping"
    // outbox_messages row for id has published_at NOT NULL

@Test void rolledBackTransactionPublishesNothing()
    // append inside a TransactionTemplate that calls status.setRollbackOnly()
    // count(*) from outbox_messages == 0; no record on the topic within 2 s

@Test void concurrentRelaysPublishEveryMessageExactlyOnce()
    // relay scheduling disabled for this class (platform.outbox.poll-interval-ms=3600000)
    // append 200 messages; Concurrently.run(4, relay::publishPending)
    // consume: exactly 200 records, 200 distinct message-ids

@Test void appendOutsideATransactionFails()
    // assertThatThrownBy(() -> outbox.append(...)).isInstanceOf(IllegalTransactionStateException.class)
```

```java
@Test void secondDeliveryOfTheSameMessageIsRejected()
    // in tx: firstDelivery("c1", id) == true; second tx: firstDelivery("c1", id) == false
@Test void sameMessageIdIsNewForAnotherConsumer()
    // firstDelivery("c1", id) == true; firstDelivery("c2", id) == true
```

- [ ] **Step 3: Run** `mvn -pl platform-starter verify` — Expected: compilation failure / tests fail (classes missing).
- [ ] **Step 4: Implement** the classes above. `trace_context` stays `NULL` in this task (Task 2 fills it).
- [ ] **Step 5: Run** `mvn -pl platform-starter verify` — Expected: `Tests run: 6, Failures: 0`.
- [ ] **Step 6: Commit** — `git init -b main` first (copy `docs/` in), then `git add . && git commit -m "feat(platform): transactional outbox and inbox"`.

---

### Task 2: Trace context through the outbox, and tracing defaults

**Files:**
- Modify: `platform-starter/.../outbox/OutboxWriter.java`, `.../outbox/OutboxRelay.java`, `.../PlatformAutoConfiguration.java`
- Create: `.../platform/tracing/TraceIdResponseFilter.java`
- Test: `platform-starter/src/test/java/.../platform/OutboxTracingIntegrationTest.java`

**Interfaces:**
- Consumes: Task 1 classes.
- Produces:
  - `OutboxWriter` captures the current trace context with `Propagator.inject(tracer.currentTraceContext().context(), map, Map::put)` and stores the map as JSON in `trace_context` (nothing stored when there is no current span or no `Tracer` bean — use `ObjectProvider`).
  - `OutboxRelay` restores it per message: `propagator.extract(map, Map::get)` → span named `outbox publish <message-type>`, started and put in scope with `tracer.withSpan(span)` around `kafka.send(...)`, ended afterwards. With template observation on, the producer span and the `traceparent` header become children of the original request's trace instead of the relay's scheduler thread.
  - `TraceIdResponseFilter` (`OncePerRequestFilter`, registered only when a `Tracer` bean exists in a servlet app) sets response header `X-Trace-Id` to the current trace id.
  - A `ContextPropagatingTaskDecorator` bean, `@ConditionalOnMissingBean`.

- [ ] **Step 1: Write the failing test** (class annotated `@AutoConfigureTracing` — the Boot 4 replacement for `@AutoConfigureObservability`; confirm the annotation's package against the 4.2 reference — and with OTLP export disabled):

```java
@Test void consumerSeesTheTraceOfTheRequestThatWroteTheMessage()
    // Observation.createNotStarted("test.request", registry).observe(() -> {
    //     traceId = tracer.currentSpan().context().traceId();
    //     transactionTemplate.executeWithoutResult(s -> outbox.append("t-trace", "alice", "Ping", new Ping("x")));
    // });
    // await the record; header traceparent matches "00-" + traceId + "-[0-9a-f]{16}-01"

@Test void messageWrittenWithoutATraceIsStillPublished()
    // append outside any observation; record arrives; trace_context column is NULL

@Test void httpResponsesCarryTheTraceId()
    // test controller GET /ping in TestApplication; response header X-Trace-Id matches [0-9a-f]{32}
```

- [ ] **Step 2: Run** `mvn -pl platform-starter verify -Dtest=OutboxTracingIntegrationTest` — Expected: first and third tests FAIL (header missing / trace id differs).
- [ ] **Step 3: Implement** as described in Interfaces.
- [ ] **Step 4: Run** `mvn -pl platform-starter verify` — Expected: all 9 tests pass.
- [ ] **Step 5: Commit** — `feat(platform): carry trace context through the outbox`.

---

### Task 3: Simulators (market data and liquidity provider)

**Files:**
- Create: `simulators/market-data-simulator/pom.xml`, `.../bullion/sim/marketdata/MarketDataSimulatorApplication.java`, `.../SpotPriceController.java`, `.../RandomWalkPrices.java`, `src/main/resources/application.yml`
- Create: `simulators/liquidity-provider-simulator/pom.xml`, `.../bullion/sim/lp/LiquidityProviderSimulatorApplication.java`, `.../HedgeOrderController.java`, `.../FillBook.java`, `src/main/resources/application.yml`
- Test: `.../marketdata/SpotPriceControllerTest.java`, `.../lp/HedgeOrderControllerTest.java`
- Modify: root `pom.xml` modules

**Interfaces:**
- Produces (HTTP contracts other tasks call):
  - `GET /v1/spot/{metal}` → `200 {"metal":"XAU","price":3012.45,"currency":"EUR","timestamp":"…"}`; price **per troy ounce**; unknown metal → `404`. This is the shape `HttpPriceProvider.SpotPriceResponse` already reads.
  - `POST /v1/orders {"clientRef":"<uuid>","metal":"XAU","side":"BUY","grams":10.0000}` → `200 {"fillId":"<uuid>","clientRef":…,"metal":…,"side":…,"grams":…,"pricePerGram":96.85,"status":"FILLED"}`. Same `clientRef` → the identical original fill.
- Values: `sim.base-prices.XAU: 3000.00`, `sim.base-prices.XAG: 35.00` (EUR/oz); each request moves the price by a uniform random step within ±0.05 %, never more than ±5 % from base. LP fills at base/31.1034768 per gram ±0.1 % (`sim.lp.base-price-per-gram.XAU: 96.45`, `XAG: 1.13`). Ports from `server.port` (9001 default for market data, 9003 for LP). Dependencies: `spring-boot-starter-webmvc`, `-actuator`, `-validation` only — simulators are outside parties and do not use `platform-starter`.

- [ ] **Step 1: Write the failing tests** (`@WebMvcTest` or `@SpringBootTest(webEnvironment = RANDOM_PORT)` with `RestClient`):

```java
@Test void spotPriceStaysWithinFivePercentOfTheBasePrice()   // 1,000 calls for XAU, every price in [2850.00, 3150.00]
@Test void unknownMetalIsNotFound()                          // GET /v1/spot/XPT → 404
@Test void sameClientRefReturnsTheOriginalFill()             // two POSTs, same clientRef → equal fillId and pricePerGram
@Test void differentClientRefsGetDifferentFills()            // fillIds differ
@Test void nonPositiveGramsIsBadRequest()                    // grams 0 → 400
```

- [ ] **Step 2: Run** `mvn -pl simulators/market-data-simulator,simulators/liquidity-provider-simulator verify` — Expected: FAIL.
- [ ] **Step 3: Implement.** `FillBook` is a `ConcurrentHashMap<UUID, Fill>` using `computeIfAbsent`.
- [ ] **Step 4: Run** the same command — Expected: 5 tests pass.
- [ ] **Step 5: Commit** — `feat(sim): market data and liquidity provider simulators`.

---

### Task 4: price-service

**Files:**
- Create: `services/price-service/pom.xml` (deps: `platform-starter`? **no** — price-service has no database; it uses `spring-boot-starter-webmvc`, `-data-redis`, `-restclient`, `-kafka`, `-opentelemetry`, `-actuator`, `-validation`, resilience4j `circuitbreaker`, `retry`, `micrometer`; test: Testcontainers Redis via `GenericContainer`, Kafka, WireMock)
- Copy and repackage from `../resilient-price-feed/src/main/java/io/github/mojtaba98mz/pricefeed/` into `io.github.mojtaba98mz.bullion.price`: `config/ResilienceConfig`, `config/PriceFeedProperties`, `provider/*`, `price/PriceService`, `price/PriceResult`, `price/LastKnownPriceCache`, `price/Metal`, `price/PriceUnavailableException`, `api/PriceController`, `api/PriceResponse`. Rename `price/Quote` → `price/SpotPrice` (the word "quote" belongs to trading-service). Port `LastKnownPriceCache` to `JsonMapper`.
- Create: `.../price/tick/PriceTick.java`, `.../price/tick/PriceTickPublisher.java`, `.../price/tick/PriceTickSchedule.java`, `.../price/tick/TickTopicConfig.java`, `src/main/resources/application.yml` (port 8081; providers `primary` → `http://localhost:9001`, `secondary` → `http://localhost:9002`)
- Copy and adapt tests: `../resilient-price-feed/src/test/java/.../price/PriceFeedIntegrationTest.java`, `.../support/IntegrationTestSupport.java` (add a Kafka container)
- Create test: `.../price/tick/PriceTickPublisherIntegrationTest.java`

**Interfaces:**
- Produces:
  - `PriceTick(Metal metal, BigDecimal pricePerGram, String currency, String source, Instant observedAt)` published to `prices.ticks`, key = metal name, headers `message-id` (random UUID) and `message-type: PriceTick`. `pricePerGram = pricePerOunce / 31.1034768`, scale 4, HALF_UP.
  - `PriceTickPublisher.publishAll()` — for each `Metal`, calls `PriceService.latest(metal)` and publishes **only fresh** results. A stale price or `PriceUnavailableException` publishes nothing for that metal (trading-service must stop quoting rather than quote an old price). Direct `KafkaTemplate` send, no outbox: there is no database, and a lost tick is replaced a second later.
  - `PriceTickSchedule` — separate bean, `@ConditionalOnProperty(name = "pricefeed.ticks.enabled", matchIfMissing = true)`, calls `publishAll()` from `@Scheduled(fixedDelayString = "${pricefeed.tick-interval-ms:1000}")`. Every test sets `pricefeed.ticks.enabled=false` so background fetches never disturb WireMock request counts or breaker state; the tick tests call `publishAll()` directly.

- [ ] **Step 1: Port the six existing tests** and make them compile against the new package and `SpotPrice` (add `pricefeed.ticks.enabled=false` to `IntegrationTestSupport`).
- [ ] **Step 2: Write the failing tests:**

```java
@Test void publishesAPerGramTickForEachMetal()
    // primary returns XAU 3110.35 and XAG 31.10 per oz; publisher.publishAll()
    // await records on prices.ticks with keys "XAU" and "XAG";
    // XAU pricePerGram == 100.0001, XAG == 0.9999, source "primary", header message-type "PriceTick"
@Test void publishesNoTickWhenOnlyAStalePriceIsAvailable()
    // healthy primary, publishAll() → one XAU tick; then both providers return 500, publishAll() again
    // → no further XAU tick within 2 s (the stale cached price is not published)
```

- [ ] **Step 3: Run** `mvn -pl services/price-service verify` — Expected: ported tests pass, two new ones FAIL.
- [ ] **Step 4: Implement** `PriceTick`, `PriceTickPublisher`, `PriceTickSchedule`, `TickTopicConfig` (`prices.ticks`, 3 partitions, `retention.ms` 3600000).
- [ ] **Step 5: Run** `mvn -pl services/price-service verify` — Expected: 8 tests pass.
- [ ] **Step 6: Commit** — `feat(price): price-service publishing per-gram ticks`.

---

### Task 5: ledger-service

**Files:**
- Create: `services/ledger-service/pom.xml` (deps: `platform-starter`, `-webmvc`, `-validation`, `-actuator`; tests as Global Constraints)
- Create under `io.github.mojtaba98mz.bullion.ledger`: `LedgerServiceApplication`, `ClockConfig`, `account/Asset`, `account/AccountType`, `account/AccountRepository`, `account/Balance`, `posting/LedgerTransaction` (builder of postings with `assertBalanced()`), `posting/LedgerService`, `hold/HoldRepository`, `messages/ReserveFunds`, `messages/BookTrade`, `messages/FundsReserved`, `messages/ReservationRejected`, `messages/ReserveFundsReply`, `messages/TradeBooked`, `messaging/LedgerCommandListener`, `messaging/LedgerTopicsConfig`, `api/LedgerController`, `api/DepositRequest`, `api/BalanceResponse`, `api/ApiExceptionHandler`
- Create: `src/main/resources/db/migration/V1__ledger.sql`, `src/main/resources/application.yml` (port 8082, datasource `jdbc:postgresql://localhost:5432/ledger`, user/password `ledger`)
- Test: `.../support/IntegrationTestSupport.java`, `.../support/Concurrently.java`, `.../LedgerCommandsIntegrationTest.java`, `.../api/DepositApiIntegrationTest.java`

Schema essentials (`V1__ledger.sql`), extending gold-trading-ledger's with `available` and holds:

```sql
accounts(id UUID PK, owner_id VARCHAR(64), asset VARCHAR(8) CHECK IN ('EUR','XAU','XAG'),
         type VARCHAR(16) CHECK IN ('CUSTOMER','HOUSE'), balance NUMERIC(24,8) DEFAULT 0, available NUMERIC(24,8) DEFAULT 0,
         UNIQUE(owner_id, asset),
         CHECK (type <> 'CUSTOMER' OR (available >= 0 AND available <= balance)))
ledger_transactions(id UUID PK, type CHECK IN ('DEPOSIT','BUY'), reference VARCHAR(255) UNIQUE, created_at TIMESTAMPTZ)
postings(id UUID PK, transaction_id FK, account_id FK, asset, amount NUMERIC(24,8) CHECK (amount <> 0))
holds(id UUID PK, order_id UUID UNIQUE, account_id FK, amount NUMERIC(24,8) CHECK (amount > 0),
      status CHECK IN ('HELD','CAPTURED','RELEASED'), created_at, updated_at)
-- seed: HOUSE accounts for EUR, XAU, XAG
```

**Interfaces:**
- Consumes: `OutboxWriter`, `InboxGuard`, `IncomingMessage` (Task 1).
- Produces:
  - Commands on `ledger.commands` (message-type = record name): `ReserveFunds(UUID orderId, String customerId, BigDecimal amount)`, `BookTrade(UUID orderId, String customerId, Asset metal, BigDecimal grams, BigDecimal amountEur)`. The command id is the `message-id` header.
  - Replies on `ledger.replies`, key = customer id: `FundsReserved(UUID orderId, UUID holdId)`, `ReservationRejected(UUID orderId, String reason)` with reason `INSUFFICIENT_FUNDS`, `TradeBooked(UUID orderId, UUID transactionId)`.
  - `LedgerService.deposit(String customerId, BigDecimal amountEur, String reference): DepositResult(UUID transactionId, boolean created)`
  - `sealed interface ReserveFundsReply permits FundsReserved, ReservationRejected` (in `messages`).
  - `LedgerService.reserve(ReserveFunds command): ReserveFundsReply` — guarded `UPDATE accounts SET available = available - :amount WHERE id = :id AND available >= :amount`; on success inserts the hold.
  - `LedgerService.bookTrade(BookTrade command): TradeBooked` — captures the order's `HELD` hold (guarded `WHERE status = 'HELD'`; `amountEur` must equal the hold amount, else `IllegalStateException`), inserts four postings (customer EUR −, house EUR +, house metal −, customer metal +) and applies `AccountRepository.applyDelta(UUID id, BigDecimal balanceDelta, BigDecimal availableDelta): boolean` in account-id order. The customer EUR leg moves `balance` only (its `available` dropped at reserve time); every other leg moves both.
  - `LedgerCommandListener` — `@KafkaListener(topics = "${ledger.topics.commands}", groupId = "ledger-service")`, one DB transaction per record: `inbox.firstDelivery("ledger-service", id)`, dispatch on type, reply through the outbox to `ledger.topics.replies`. Unknown type: log a warning and return (offset committed).
  - REST: `POST /api/v1/customers/{customerId}/deposits` with required `Idempotency-Key` header and `{"amountEur": 1000.00}` → `201 {"transactionId"}` first time, `200` with the same id after; missing header → `400`; amount ≤ 0 → `400`. `GET /api/v1/customers/{customerId}/balances` → `[{"asset":"EUR","balance":…,"available":…}, …]`. The deposit endpoint is the M1 stand-in until payment-service (M3).

- [ ] **Step 1: Write the failing tests.** `IntegrationTestSupport` truncates all tables except house accounts (zeroed) before each test and asserts after each test:
  every asset's postings sum to zero; every balance equals the sum of its postings; every customer account's
  `available = balance − sum(HELD holds on it)`. Commands are sent with a test `KafkaTemplate` setting both headers;
  replies are read with a `KafkaConsumer` on `ledger.replies`.

```java
@Test void reserveThenBookMovesMoneyAndMetal()
    // deposit alice 1000.00; send ReserveFunds(o1, alice, 964.50) → reply FundsReserved(o1, holdId)
    // balances: EUR balance 1000.00 available 35.50
    // send BookTrade(o1, alice, XAU, 10.0000, 964.50) → reply TradeBooked(o1, txId)
    // EUR balance 35.50 available 35.50; XAU balance 10.0000 available 10.0000; hold status CAPTURED
@Test void reservationBeyondAvailableFundsIsRejected()
    // deposit 100.00; ReserveFunds 100.01 → ReservationRejected(o, "INSUFFICIENT_FUNDS"); no hold row
@Test void redeliveredCommandIsAppliedAndAnsweredOnce()
    // send the same ReserveFunds record (same message-id) 3 times → 1 hold, exactly 1 reply within 3 s
@Test void concurrentReservationsNeverExceedAvailableFunds()
    // deposit 1000.00; Concurrently.run(20, () -> ledgerService.reserve(new ReserveFunds(randomOrder, alice, 100.00)))
    //   inside a TransactionTemplate → exactly 10 FundsReserved, available 0.00
@Test void unreadableCommandIsSkippedAndTheNextOneIsProcessed()
    // send message-type "Nonsense", then a ReserveFunds with payload "{not json", then a valid ReserveFunds
    // → the valid one is answered within 10 s
```

```java
@Test void depositWithTheSameIdempotencyKeyCreditsOnce()    // two POSTs → 201 then 200, same transactionId, balance 1000.00
@Test void depositWithoutIdempotencyKeyIsBadRequest()        // 400 problem detail
```

- [ ] **Step 2: Run** `mvn -pl services/ledger-service -am verify` — Expected: FAIL.
- [ ] **Step 3: Implement** the schema, repositories, service, listener, controller and `LedgerTopicsConfig` (`ledger.commands`, `ledger.replies`, 6 partitions each).
- [ ] **Step 4: Run** `mvn -pl services/ledger-service -am verify` — Expected: 7 tests pass, invariants hold after each.
- [ ] **Step 5: Commit** — `feat(ledger): ledger-service with holds and Kafka commands`.

---

### Task 6: trading-service — price cache and quotes

**Files:**
- Create: `services/trading-service/pom.xml` (deps: `platform-starter`, `-webmvc`, `-validation`, `-restclient`, `-actuator`; tests as Global Constraints + WireMock)
- Create under `io.github.mojtaba98mz.bullion.trading`: `TradingServiceApplication`, `ClockConfig`, `TradingProperties`, `price/Metal`, `price/PriceTick`, `price/PriceCache`, `quote/Side`, `quote/QuotePricing`, `quote/Quote`, `quote/QuoteRepository`, `quote/QuoteService`, `quote/PriceUnavailableException`, `api/QuoteController`, `api/CreateQuoteRequest`, `api/QuoteResponse`, `api/ApiExceptionHandler`
- Create: `src/main/resources/db/migration/V1__trading.sql` (both `quotes` and `orders` tables — Task 7 uses `orders`), `src/main/resources/application.yml` (port 8083, datasource `jdbc:postgresql://localhost:5432/trading`, user/password `trading`)
- Test: `.../quote/QuotePricingTest.java`, `.../support/IntegrationTestSupport.java` (PostgreSQL, Kafka, WireMock for the LP, a mutable `Clock` bean overriding `ClockConfig`, reset to real time before each test; tests that need a price publish a fresh tick themselves, and no test ever ticks `XAG`), `.../quote/QuoteApiIntegrationTest.java`

Schema:

```sql
quotes(id UUID PK, customer_id VARCHAR(64), metal VARCHAR(8), side VARCHAR(4), grams NUMERIC(18,4),
       price_per_gram NUMERIC(18,2), total NUMERIC(18,2), expires_at TIMESTAMPTZ, created_at TIMESTAMPTZ)
orders(id UUID PK, customer_id VARCHAR(64), quote_id UUID UNIQUE REFERENCES quotes, idempotency_key VARCHAR(255) UNIQUE,
       metal, side, grams NUMERIC(18,4), total NUMERIC(18,2), status VARCHAR(16),
       hedge_fill_id VARCHAR(64), hedge_price_per_gram NUMERIC(18,2), created_at, updated_at)
```

**Interfaces:**
- Consumes: `prices.ticks` records (`PriceTick` JSON as produced by Task 4 — trading keeps its own copy of the record).
- Produces:
  - `TradingProperties` (`trading.*`): `spread` 0.005, `quote-validity` 10s, `max-price-age` 5s, `max-grams` 10000, `topics.prices` `prices.ticks`, `topics.ledger-commands` `ledger.commands`, `topics.ledger-replies` `ledger.replies`, `topics.events` `trading.events`, `liquidity-provider.base-url` `http://localhost:9003`, `liquidity-provider.connect-timeout` 500ms, `liquidity-provider.read-timeout` 2s.
  - `PriceCache.latest(Metal metal): Optional<PriceTick>` — `@KafkaListener` on `prices.ticks` with group id `trading-prices-${random.uuid}` and `auto.offset.reset=latest` (every instance needs every tick); keeps the newest tick per metal by `observedAt`.
  - `QuotePricing.price(BigDecimal midPerGram, Side side, BigDecimal grams, BigDecimal spread): Priced(BigDecimal pricePerGram, BigDecimal total)` — BUY `mid × (1 + spread)`, SELL `mid × (1 − spread)`, price scale 2 HALF_UP, total = price × grams, scale 2 HALF_UP.
  - `QuoteService.create(String customerId, Metal metal, Side side, BigDecimal grams): Quote` — throws `PriceUnavailableException` when there is no tick or it is older than `max-price-age`.
  - `QuoteRepository.find(UUID id): Optional<Quote>`; `Quote(UUID id, String customerId, Metal metal, Side side, BigDecimal grams, BigDecimal pricePerGram, BigDecimal total, Instant expiresAt)`.
  - `POST /api/v1/customers/{customerId}/quotes {"metal":"XAU","side":"BUY","grams":10}` → `201 {"quoteId","metal","side","grams","pricePerGram","total","currency":"EUR","expiresAt"}`. `SELL` → `400` "SELL is not supported yet" (M2). Price unavailable → `503`.

- [ ] **Step 1: Write the failing tests:**

```java
// QuotePricingTest
@Test void buyAddsTheSpreadAndRoundsHalfUp()   // mid 96.4500, BUY, 10.0000 g, spread 0.005 → 96.93 per gram, total 969.30
@Test void sellSubtractsTheSpread()            // mid 96.4500, SELL, 2.5000 g → 95.97, total 239.93
```

```java
// QuoteApiIntegrationTest — ticks are published to prices.ticks by the test, repeatedly until the cache has them
@Test void quoteIsPricedFromTheLatestTickAndExpiresInTenSeconds()
    // tick XAU 96.4500 → POST quote BUY 10 → 201, pricePerGram 96.93, total 969.30, expiresAt = clock.now + 10 s
@Test void quoteIsRefusedBeforeAnyPriceArrivedOrWhenThePriceIsStale()
    // XAG never ticked → 503; tick XAU then advance clock 6 s → 503
@Test void quoteRejectsNonPositiveOrOverPreciseGrams()
    // grams 0, -1, 0.00001, 10000.0001 → 400 each
@Test void sellIsNotSupportedYet()             // → 400
```

- [ ] **Step 2: Run** `mvn -pl services/trading-service -am verify` — Expected: FAIL.
- [ ] **Step 3: Implement** the classes and migration.
- [ ] **Step 4: Run** the same command — Expected: 6 tests pass.
- [ ] **Step 5: Commit** — `feat(trading): price cache and quotes`.

---

### Task 7: trading-service — orders and the happy-path buy

**Files:**
- Create under `io.github.mojtaba98mz.bullion.trading`: `order/OrderStatus`, `order/Order`, `order/OrderRepository`, `order/OrderService`, `order/PlacedOrder`, `order/QuoteNotFoundException`, `order/QuoteExpiredException`, `order/QuoteAlreadyOrderedException`, `order/IdempotencyKeyReuseException`, `hedge/LiquidityProviderClient`, `hedge/HedgeRequest`, `hedge/HedgeFill`, `saga/TradeSaga`, `saga/LedgerReplyListener`, `messages/ReserveFunds`, `messages/BookTrade`, `messages/FundsReserved`, `messages/ReservationRejected`, `messages/TradeBooked`, `messages/OrderFilled`, `messages/OrderRejected`, `messaging/TradingTopicsConfig`, `api/OrderController`, `api/PlaceOrderRequest`, `api/OrderResponse`
- Modify: `api/ApiExceptionHandler.java`
- Test: `.../order/BuyFlowIntegrationTest.java`, `.../order/OrderApiIntegrationTest.java`

**Interfaces:**
- Consumes: `Quote`, `QuoteRepository.find`, `TradingProperties` (Task 6); `OutboxWriter`, `InboxGuard`, `IncomingMessage` (Task 1); ledger message shapes from Task 5 (own copies, `Metal` in place of `Asset`); LP contract from Task 3.
- Produces:
  - `OrderStatus { ACCEPTED, FUNDS_RESERVED, HEDGED, FILLED, REJECTED }` (subset of design §5; M2 adds the rest).
  - `OrderRepository.transition(UUID id, OrderStatus from, OrderStatus to): boolean` — guarded `UPDATE … WHERE id = ? AND status = ?`.
  - `OrderService.place(String customerId, UUID quoteId, String idempotencyKey): PlacedOrder(Order order, boolean created)` — one transaction: validate the quote (missing or another customer's → `QuoteNotFoundException`; `expiresAt` before `clock.instant()` → `QuoteExpiredException`), `INSERT … ON CONFLICT (idempotency_key) DO NOTHING`; on conflict load by key and return it if it is for the same quote, else `IdempotencyKeyReuseException`; a `quote_id` unique violation → `QuoteAlreadyOrderedException`; on insert append `ReserveFunds(orderId, customerId, total)` to `ledger.commands`.
  - `TradeSaga.onFundsReserved(UUID messageId, FundsReserved reply)`: tx 1 = inbox + `ACCEPTED → FUNDS_RESERVED`; stop if either is false. Then, **outside any transaction**, `LiquidityProviderClient.hedge(HedgeRequest(orderId, metal, side, grams)): HedgeFill(String fillId, BigDecimal pricePerGram)` — built from Boot's injected `RestClient.Builder` (so the call gets a client span) with the configured timeouts. Then tx 2 = store fill, `FUNDS_RESERVED → HEDGED`, append `BookTrade`. If the hedge call throws, log at WARN with the order id and leave the order in `FUNDS_RESERVED` (M2 adds recovery and compensation).
  - `TradeSaga.onReservationRejected(UUID messageId, ReservationRejected reply)`: inbox + `ACCEPTED → REJECTED` + `OrderRejected(orderId, customerId, reason)` to `trading.events`.
  - `TradeSaga.onTradeBooked(UUID messageId, TradeBooked reply)`: inbox + `HEDGED → FILLED` + `OrderFilled(orderId, customerId, metal, side, grams, total, filledAt)` to `trading.events`.
  - `LedgerReplyListener` — `@KafkaListener(topics = "${trading.topics.ledger-replies}", groupId = "trading-service")`, dispatches on `message-type`; unknown types logged and skipped.
  - REST: `POST /api/v1/customers/{customerId}/orders` with required `Idempotency-Key` and `{"quoteId"}` → `202` when created, `200` on replay, body `{"orderId","quoteId","status","metal","side","grams","total"}`. Errors: `400` missing key, `404` quote not found, `409` expired or already ordered, `422` key reuse. `GET /api/v1/customers/{customerId}/orders/{orderId}` → `200` or `404`.
  - `TradingTopicsConfig` declares `trading.events` (6 partitions).

- [ ] **Step 1: Write the failing tests.** In `BuyFlowIntegrationTest` the test plays the ledger: it consumes `ledger.commands` and publishes replies with both headers. WireMock stubs `POST /v1/orders`.

```java
@Test void acceptedOrderReservesFundsHedgesAndBooks()
    // tick XAU 96.4500; quote BUY 10 → total 969.30; order → 202 ACCEPTED
    // ledger.commands receives ReserveFunds(orderId, alice, 969.30), key alice
    // reply FundsReserved → WireMock receives exactly one POST /v1/orders with clientRef == orderId
    // ledger.commands receives BookTrade(orderId, alice, XAU, 10.0000, 969.30); order status HEDGED
    // reply TradeBooked → order FILLED; trading.events receives OrderFilled for orderId
@Test void rejectedReservationRejectsTheOrder()            // reply ReservationRejected → REJECTED, OrderRejected event, no LP call
@Test void duplicateFundsReservedHedgesOnce()               // same FundsReserved record (same message-id) twice → one LP call, one BookTrade
@Test void failedHedgeLeavesTheOrderFundsReserved()         // WireMock returns 500 → status stays FUNDS_RESERVED, no BookTrade within 3 s
```

```java
// OrderApiIntegrationTest
@Test void sameIdempotencyKeyReturnsTheSameOrder()          // 202 then 200, same orderId, one ReserveFunds command
@Test void expiredQuoteCannotBeOrdered()                    // advance clock 11 s → 409
@Test void cannotOrderAnotherCustomersQuote()               // quote for alice, order as bob → 404
@Test void aQuoteCanBeOrderedOnlyOnce()                     // two keys, same quote → 202 then 409
@Test void sameKeyForADifferentQuoteIsRejected()            // key k1 with quote A, then k1 with quote B → 422
@Test void orderWithoutIdempotencyKeyIsBadRequest()         // 400
```

- [ ] **Step 2: Run** `mvn -pl services/trading-service -am verify` — Expected: new tests FAIL.
- [ ] **Step 3: Implement** as described in Interfaces.
- [ ] **Step 4: Run** the same command — Expected: 16 tests pass.
- [ ] **Step 5: Commit** — `feat(trading): orders and the happy-path buy saga`.

---

### Task 8: Run it all — Compose, smoke test, CI, README

**Files:**
- Create: `deploy/Dockerfile`, `deploy/docker-compose.yml`, `deploy/postgres-init.sql`, `deploy/smoke.sh`, `Makefile`, `.github/workflows/ci.yml`
- Modify: `README.md`, each service's `application.yml` only if an environment variable override is missing

**Interfaces:**
- Consumes: every module above; ports and topics from Global Constraints.
- Produces:
  - `deploy/Dockerfile` — `ARG JAR`; `FROM eclipse-temurin:21-jre`; copies the pre-built jar; `ENTRYPOINT ["java","-jar","/app.jar"]`. Jars are built on the host (`mvn -DskipTests package`), not inside Docker.
  - `deploy/docker-compose.yml` — `postgres:17-alpine` (init script creates databases/users `ledger` and `trading`), `apache/kafka:4.4.0` (single KRaft node; internal listener `kafka:19092`, host listener `localhost:9092`; healthcheck with `kafka-broker-api-versions.sh`), `redis:8.4`, `grafana/otel-lgtm:0.41.2` (ports 3000, 4318), the two market-data simulators (9001, 9002), the LP simulator (9003), price-service, ledger-service, trading-service. Services configured through environment variables (`SPRING_DATASOURCE_URL`, `SPRING_KAFKA_BOOTSTRAP_SERVERS`, `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT=http://lgtm:4318/v1/traces`, `MANAGEMENT_OTLP_METRICS_EXPORT_URL=http://lgtm:4318/v1/metrics`, provider/LP base URLs), each `depends_on` its infrastructure with `condition: service_healthy`.
  - `Makefile` targets: `build` (`mvn -B -DskipTests package`), `up` (`build` then `docker compose -f deploy/docker-compose.yml up -d --build`), `down`, `smoke` (`deploy/smoke.sh`), `test` (`mvn -B verify`).
  - `deploy/smoke.sh` (bash, `set -euo pipefail`, needs `curl` and `jq`): wait up to 120 s for the three services' `/actuator/health` to be `UP`; deposit €1,000 for `smoke-<random>`; retry quote `BUY 1 g XAU` until `201` (prices arrive within seconds); place the order and keep its `X-Trace-Id` response header; poll the order until `FILLED` (60 s timeout, prints the last status on failure); assert ledger balances `XAU = 1.0000` and `EUR = 1000.00 − total`; fetch the trace through Grafana's Tempo data source (`/api/datasources/proxy/uid/tempo/api/traces/<traceId>` — confirm the data source uid in `otel-lgtm`) and assert it contains spans whose `service.name` is both `trading-service` and `ledger-service`. Exits non-zero on any failure.
  - `.github/workflows/ci.yml` — job `test`: Temurin 21, Maven cache, `mvn -B -ntp verify`. Job `smoke` (needs `test`): `make up`, `make smoke`, on failure `docker compose -f deploy/docker-compose.yml logs`, always `make down`. Keep the existing repos' Docker API pin step only if Testcontainers 2 still needs it.
  - `README.md` — what it is (two sentences), architecture diagram (from design §4, only M1 services marked as built), the buy flow sequence (design §5 happy path), "Run it" (`make up`, `make smoke`, the three curl calls, open Grafana at `localhost:3000` → Explore → Tempo → paste the trace id), "Tests" table listing the headline tests from Tasks 5–7 with what each proves, "Roadmap" listing milestones 2–5, and the same author footer as the other repositories.

- [ ] **Step 1: Write `deploy/smoke.sh`** and run it against nothing — Expected: fails at the health wait with a clear message.
- [ ] **Step 2: Write the Dockerfile, Compose file, init script and Makefile.**
- [ ] **Step 3: Run** `make up && make smoke` — Expected: `smoke test passed: order <id> FILLED, trace <traceId> spans trading-service and ledger-service`.
- [ ] **Step 4: Open** `http://localhost:3000`, find the trace, and check it by eye: `POST /api/v1/customers/{customerId}/orders` at the root, the outbox publish and Kafka spans beneath it, ledger consume spans, the `POST /v1/orders` client span to the LP, and the final `TradeBooked` consume in trading-service. Note in the README anything that does not line up.
- [ ] **Step 5: Write `.github/workflows/ci.yml` and the README.**
- [ ] **Step 6: Run** `mvn -B verify` once more from the root — Expected: BUILD SUCCESS, 45 tests.
- [ ] **Step 7: Commit** — `feat: compose stack, smoke test, CI and README for milestone 1`. Then `make down`.
