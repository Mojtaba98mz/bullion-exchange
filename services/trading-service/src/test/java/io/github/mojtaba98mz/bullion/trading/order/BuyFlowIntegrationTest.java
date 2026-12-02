package io.github.mojtaba98mz.bullion.trading.order;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The test plays ledger-service: it reads ledger.commands and answers on ledger.replies. WireMock plays the LP; its
 * fills echo the request's clientRef and grams, as the real LP does. Recovery is off here (see RecoveryIntegrationTest).
 */
@TestPropertySource(properties = "trading.recovery.enabled=false")
class BuyFlowIntegrationTest extends IntegrationTestSupport {

    UUID orderId;
    Instant acceptedAt;

    @BeforeEach
    void placeAnOrder() {
        tick(Metal.XAU, "96.4500");
        acceptedAt = clock.instant();
        ResponseEntity<JsonNode> placed = placeOrder("alice", quote("alice", Metal.XAU, "10"), "key-" + UUID.randomUUID());
        assertThat(placed.getStatusCode().value()).isEqualTo(202);
        assertThat(placed.getBody().path("status").asString()).isEqualTo("ACCEPTED");
        orderId = UUID.fromString(placed.getBody().path("orderId").asString());
    }

    @Test
    void acceptedOrderReservesFundsHedgesAndBooks() {
        lpAnswers(fill());

        Message reserve = commands(1).getFirst();
        assertThat(reserve.type()).isEqualTo("ReserveFunds");
        assertThat(reserve.key()).isEqualTo("alice");
        assertThat(reserve.payload().path("customerId").asString()).isEqualTo("alice");
        assertThat(reserve.payload().path("asset").asString()).isEqualTo("EUR");
        assertThat(reserve.payload().path("amount").decimalValue()).isEqualByComparingTo("969.30");

        fundsReserved(UUID.randomUUID());

        List<Message> commands = commands(2);
        assertThat(commands).extracting(Message::type).containsExactly("ReserveFunds", "BookTrade");
        JsonNode book = commands.get(1).payload();
        assertThat(book.path("side").asString()).isEqualTo("BUY");
        assertThat(book.path("metal").asString()).isEqualTo("XAU");
        assertThat(book.path("grams").decimalValue()).isEqualByComparingTo("10.0000");
        assertThat(book.path("amountEur").decimalValue()).isEqualByComparingTo("969.30");
        assertThat(book.path("hedgePricePerGram").decimalValue()).isEqualByComparingTo("96.47");
        LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders"))
                .withRequestBody(matchingJsonPath("$.clientRef", equalTo(orderId.toString())))
                .withRequestBody(matchingJsonPath("$.validUntil",
                        equalTo(acceptedAt.plus(Duration.ofSeconds(30)).toString()))));
        assertThat(orderStatus("alice", orderId)).isEqualTo("HEDGED");

        ledgerReplies(UUID.randomUUID(), "alice", "TradeBooked",
                Map.of("orderId", orderId, "transactionId", UUID.randomUUID()));

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("FILLED"));
        assertThat(messages("trading.events", orderId, 1, Duration.ofSeconds(15)))
                .extracting(Message::type).containsExactly("OrderFilled");
    }

    @Test
    void rejectedReservationShowsTheReason() {
        lpAnswers(fill());
        commands(1);

        ledgerReplies(UUID.randomUUID(), "alice", "ReservationRejected",
                Map.of("orderId", orderId, "reason", "INSUFFICIENT_FUNDS"));

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("REJECTED"));
        assertThat(order().path("rejectReason").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        List<Message> events = messages("trading.events", orderId, 1, Duration.ofSeconds(15));
        assertThat(events).extracting(Message::type).containsExactly("OrderRejected");
        assertThat(events.getFirst().payload().path("reason").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        LIQUIDITY_PROVIDER.verify(0, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void duplicateFundsReservedHedgesOnce() {
        lpAnswers(fill());
        commands(1);
        UUID replyId = UUID.randomUUID();

        fundsReserved(replyId);
        fundsReserved(replyId);

        assertThat(commands(2)).extracting(Message::type).containsExactly("ReserveFunds", "BookTrade");
        assertThat(commands(Integer.MAX_VALUE, Duration.ofSeconds(3))).hasSize(2);
        LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void lpRejectionReleasesTheFunds() {
        lpAnswers(rejection("SCRIPTED"));
        commands(1);

        fundsReserved(UUID.randomUUID());

        List<Message> commands = commands(2);
        assertThat(commands).extracting(Message::type).containsExactly("ReserveFunds", "ReleaseFunds");
        assertThat(commands.get(1).payload().path("customerId").asString()).isEqualTo("alice");
        assertThat(orderStatus("alice", orderId)).isEqualTo("RELEASING");

        ledgerReplies(UUID.randomUUID(), "alice", "FundsReleased", Map.of("orderId", orderId));

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("REJECTED"));
        assertThat(order().path("rejectReason").asString()).isEqualTo("HEDGE_REJECTED");
        List<Message> events = messages("trading.events", orderId, 1, Duration.ofSeconds(15));
        assertThat(events).extracting(Message::type).containsExactly("OrderRejected");
        assertThat(events.getFirst().payload().path("reason").asString()).isEqualTo("HEDGE_REJECTED");
    }

    @Test
    void expiredHedgeIsReleasedAsExpired() {
        lpAnswers(rejection("EXPIRED"));
        commands(1);
        fundsReserved(UUID.randomUUID());
        assertThat(commands(2)).extracting(Message::type).containsExactly("ReserveFunds", "ReleaseFunds");

        ledgerReplies(UUID.randomUUID(), "alice", "FundsReleased", Map.of("orderId", orderId));

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("REJECTED"));
        assertThat(order().path("rejectReason").asString()).isEqualTo("HEDGE_EXPIRED");
    }

    @Test
    void lpServerErrorLeavesTheHedgeUnknown() {
        lpAnswers(aResponse().withStatus(500));
        commands(1);

        fundsReserved(UUID.randomUUID());

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("HEDGE_UNKNOWN"));
        assertThat(commands(Integer.MAX_VALUE, Duration.ofSeconds(3))).extracting(Message::type)
                .containsExactly("ReserveFunds");
    }

    @Test
    void lpTimeoutLeavesTheHedgeUnknown() {
        lpAnswers(fill().withFixedDelay(3000));
        commands(1);

        fundsReserved(UUID.randomUUID());

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("HEDGE_UNKNOWN"));
        assertThat(commands(Integer.MAX_VALUE, Duration.ofSeconds(3))).extracting(Message::type)
                .containsExactly("ReserveFunds");
    }

    @Test
    void hedgingIsSavedBeforeTheLpIsCalled() {
        lpAnswers(fill().withFixedDelay(1500));
        commands(1);

        fundsReserved(UUID.randomUUID());

        await().atMost(Duration.ofMillis(1400)).pollInterval(Duration.ofMillis(50))
                .until(() -> orderStatus("alice", orderId).equals("HEDGING"));
        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("HEDGED"));
    }

    private JsonNode order() {
        return api().get().uri("/api/v1/customers/alice/orders/{o}", orderId).retrieve().body(JsonNode.class);
    }

    private void fundsReserved(UUID messageId) {
        ledgerReplies(messageId, "alice", "FundsReserved", Map.of("orderId", orderId, "holdId", UUID.randomUUID()));
    }

    private List<Message> commands(int count) {
        List<Message> commands = commands(count, Duration.ofSeconds(15));
        assertThat(commands).hasSize(count);
        return commands;
    }

    private List<Message> commands(int count, Duration timeout) {
        return messages("ledger.commands", orderId, count, timeout);
    }

    private static void lpAnswers(ResponseDefinitionBuilder response) {
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).willReturn(response));
    }

    /** A fill echoing the request, as the real LP answers. */
    static ResponseDefinitionBuilder fill() {
        return aResponse().withHeader("Content-Type", "application/json").withBody("""
                {"clientRef":"{{jsonPath request.body '$.clientRef'}}","metal":"{{jsonPath request.body '$.metal'}}",
                 "side":"{{jsonPath request.body '$.side'}}","grams":{{jsonPath request.body '$.grams'}},
                 "status":"FILLED","reason":null,"fillId":"%s","pricePerGram":96.47}
                """.formatted(UUID.randomUUID()));
    }

    static ResponseDefinitionBuilder rejection(String reason) {
        return aResponse().withHeader("Content-Type", "application/json").withBody("""
                {"clientRef":"{{jsonPath request.body '$.clientRef'}}","metal":"{{jsonPath request.body '$.metal'}}",
                 "side":"{{jsonPath request.body '$.side'}}","grams":{{jsonPath request.body '$.grams'}},
                 "status":"REJECTED","reason":"%s","fillId":null,"pricePerGram":null}
                """.formatted(reason));
    }
}
