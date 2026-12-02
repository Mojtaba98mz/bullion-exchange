package io.github.mojtaba98mz.bullion.trading.recovery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.mojtaba98mz.bullion.trading.order.Order;
import io.github.mojtaba98mz.bullion.trading.order.OrderRepository;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.support.Concurrently;
import io.github.mojtaba98mz.bullion.trading.support.IntegrationTestSupport;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The recovery job runs every 100 ms, but it compares next_attempt_at with the test clock, so nothing is recovered
 * until a test moves time forward.
 */
@TestPropertySource(properties = "trading.recovery.interval-ms=100")
class RecoveryIntegrationTest extends IntegrationTestSupport {

    @Autowired
    OrderRepository orders;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    MeterRegistry meters;

    @Test
    void orderStuckInAcceptedGetsItsReservationSentAgain() {
        UUID order = placeOrder();
        assertThat(commands(order, 1)).extracting(Message::type).containsExactly("ReserveFunds");

        clock.advance(Duration.ofSeconds(6));

        List<Message> commands = commands(order, 2);
        assertThat(commands).extracting(Message::type).containsExactly("ReserveFunds", "ReserveFunds");
        assertThat(commands.get(1).id()).isNotEqualTo(commands.get(0).id());
        assertThat(commands.get(1).payload()).isEqualTo(commands.get(0).payload());
    }

    @Test
    void hedgeUnknownIsResolvedByLookingUpTheFill() {
        lpPostAnswers(fill().withFixedDelay(3000));
        UUID order = placeOrder();
        commands(order, 1);
        fundsReserved(order, UUID.randomUUID());
        awaitStatus(order, "HEDGE_UNKNOWN");
        LIQUIDITY_PROVIDER.stubFor(get(urlEqualTo("/v1/orders/" + order)).willReturn(lookupFill(order)));

        clock.advance(Duration.ofSeconds(6));

        awaitStatus(order, "HEDGED");
        assertThat(commands(order, 2)).extracting(Message::type).containsExactly("ReserveFunds", "BookTrade");
        LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void hedgeNotFoundWhileValidIsSentAgainWithTheSameRequest() {
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).inScenario("resend").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(500)).willSetStateTo("second"));
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).inScenario("resend").whenScenarioStateIs("second")
                .willReturn(fill()));
        UUID order = placeOrder();
        LIQUIDITY_PROVIDER.stubFor(get(urlEqualTo("/v1/orders/" + order)).willReturn(aResponse().withStatus(404)));
        commands(order, 1);
        fundsReserved(order, UUID.randomUUID());
        awaitStatus(order, "HEDGE_UNKNOWN");

        clock.advance(Duration.ofSeconds(6));

        awaitStatus(order, "HEDGED");
        List<LoggedRequest> posts = LIQUIDITY_PROVIDER.findAll(postRequestedFor(urlEqualTo("/v1/orders")));
        assertThat(posts).hasSize(2);
        JsonNode first = json.readTree(posts.get(0).getBodyAsString());
        JsonNode second = json.readTree(posts.get(1).getBodyAsString());
        assertThat(second.path("clientRef")).isEqualTo(first.path("clientRef"));
        assertThat(second.path("validUntil")).isEqualTo(first.path("validUntil"));
    }

    @Test
    void hedgeNotFoundAfterItsValidityIsReleasedAsExpired() {
        lpPostAnswers(aResponse().withStatus(500));
        UUID order = placeOrder();
        LIQUIDITY_PROVIDER.stubFor(get(urlEqualTo("/v1/orders/" + order)).willReturn(aResponse().withStatus(404)));
        commands(order, 1);
        fundsReserved(order, UUID.randomUUID());
        awaitStatus(order, "HEDGE_UNKNOWN");

        clock.advance(Duration.ofSeconds(33)); // past the 30 s validity plus the 2 s clock-skew margin

        awaitStatus(order, "RELEASING");
        assertThat(commands(order, 2)).extracting(Message::type).containsExactly("ReserveFunds", "ReleaseFunds");
        ledgerReplies(UUID.randomUUID(), "alice", "FundsReleased", Map.of("orderId", order));
        awaitStatus(order, "REJECTED");
        assertThat(order(order).path("rejectReason").asString()).isEqualTo("HEDGE_EXPIRED");
    }

    @Test
    void orderStuckInHedgedGetsBookTradeSentAgain() {
        lpPostAnswers(fill());
        UUID order = placeOrder();
        commands(order, 1);
        fundsReserved(order, UUID.randomUUID());
        awaitStatus(order, "HEDGED");
        Message book = commands(order, 2).get(1);

        clock.advance(Duration.ofSeconds(6));

        List<Message> commands = commands(order, 3);
        assertThat(commands).extracting(Message::type).containsExactly("ReserveFunds", "BookTrade", "BookTrade");
        assertThat(commands.get(2).payload()).isEqualTo(book.payload());
    }

    @Test
    void lateReplyAfterARecoveryResendHedgesOnce() {
        lpPostAnswers(fill());
        UUID order = placeOrder();
        commands(order, 1);
        clock.advance(Duration.ofSeconds(6));
        commands(order, 2);

        fundsReserved(order, UUID.randomUUID());
        fundsReserved(order, UUID.randomUUID());

        awaitStatus(order, "HEDGED");
        assertThat(commands(order, Integer.MAX_VALUE, Duration.ofSeconds(3))).extracting(Message::type)
                .containsExactly("ReserveFunds", "ReserveFunds", "BookTrade");
        LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void concurrentClaimsNeverReturnTheSameOrderTwice() throws Exception {
        for (int i = 0; i < 20; i++) {
            placeOrder();
        }
        // A "now" far ahead of the test clock: only these claims see the orders as due, not the scheduled job.
        var farFuture = clock.instant().plus(Duration.ofHours(1));

        List<List<Order>> claims = Concurrently.run(4, () -> transactions.execute(status ->
                orders.claimDue(20, farFuture)));

        List<UUID> claimed = new ArrayList<>();
        claims.forEach(batch -> batch.forEach(o -> claimed.add(o.id())));
        assertThat(claimed).hasSize(20).doesNotHaveDuplicates();
    }

    @Test
    void stuckOrdersAreCountedByStatus() {
        lpPostAnswers(aResponse().withStatus(500));
        UUID order = placeOrder();
        LIQUIDITY_PROVIDER.stubFor(get(urlEqualTo("/v1/orders/" + order)).willReturn(aResponse().withStatus(500)));
        commands(order, 1);
        fundsReserved(order, UUID.randomUUID());
        awaitStatus(order, "HEDGE_UNKNOWN");

        clock.advance(Duration.ofMinutes(3));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                meters.get("trading.orders.stuck").tag("status", "HEDGE_UNKNOWN").gauge().value()).isEqualTo(1.0));
        assertThat(orderStatus("alice", order)).isEqualTo("HEDGE_UNKNOWN");
    }

    private UUID placeOrder() {
        tick(Metal.XAU, "96.4500");
        JsonNode placed = placeOrder("alice", quote("alice", Metal.XAU, "10"), "key-" + UUID.randomUUID()).getBody();
        return UUID.fromString(placed.path("orderId").asString());
    }

    private JsonNode order(UUID order) {
        return api().get().uri("/api/v1/customers/alice/orders/{o}", order).retrieve().body(JsonNode.class);
    }

    private void awaitStatus(UUID order, String status) {
        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", order).equals(status));
    }

    private void fundsReserved(UUID order, UUID messageId) {
        ledgerReplies(messageId, "alice", "FundsReserved", Map.of("orderId", order, "holdId", UUID.randomUUID()));
    }

    private List<Message> commands(UUID order, int count) {
        List<Message> commands = commands(order, count, Duration.ofSeconds(15));
        assertThat(commands).hasSize(count);
        return commands;
    }

    private List<Message> commands(UUID order, int count, Duration timeout) {
        return messages("ledger.commands", order, count, timeout);
    }

    private static void lpPostAnswers(ResponseDefinitionBuilder response) {
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).willReturn(response));
    }

    private static ResponseDefinitionBuilder fill() {
        return aResponse().withHeader("Content-Type", "application/json").withBody("""
                {"clientRef":"{{jsonPath request.body '$.clientRef'}}","metal":"{{jsonPath request.body '$.metal'}}",
                 "side":"{{jsonPath request.body '$.side'}}","grams":{{jsonPath request.body '$.grams'}},
                 "status":"FILLED","reason":null,"fillId":"f-1","pricePerGram":96.47}
                """);
    }

    private static ResponseDefinitionBuilder lookupFill(UUID order) {
        return aResponse().withHeader("Content-Type", "application/json").withBody("""
                {"clientRef":"%s","metal":"XAU","side":"BUY","grams":10.0000,
                 "status":"FILLED","reason":null,"fillId":"f-1","pricePerGram":96.47}
                """.formatted(order));
    }
}
