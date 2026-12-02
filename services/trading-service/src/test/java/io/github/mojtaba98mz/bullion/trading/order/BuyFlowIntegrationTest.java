package io.github.mojtaba98mz.bullion.trading.order;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/** The test plays ledger-service: it reads ledger.commands and answers on ledger.replies. */
class BuyFlowIntegrationTest extends IntegrationTestSupport {

    UUID orderId;

    @BeforeEach
    void placeAnOrder() {
        tick(Metal.XAU, "96.4500");
        ResponseEntity<JsonNode> placed = placeOrder("alice", quote("alice", Metal.XAU, "10"), "key-" + UUID.randomUUID());
        assertThat(placed.getStatusCode().value()).isEqualTo(202);
        assertThat(placed.getBody().path("status").asString()).isEqualTo("ACCEPTED");
        orderId = UUID.fromString(placed.getBody().path("orderId").asString());
    }

    @Test
    void acceptedOrderReservesFundsHedgesAndBooks() {
        liquidityProviderFills();

        Message reserve = commands(1).getFirst();
        assertThat(reserve.type()).isEqualTo("ReserveFunds");
        assertThat(reserve.key()).isEqualTo("alice");
        assertThat(reserve.payload().path("customerId").asString()).isEqualTo("alice");
        assertThat(reserve.payload().path("amount").decimalValue()).isEqualByComparingTo("969.30");

        fundsReserved(UUID.randomUUID());

        List<Message> commands = commands(2);
        assertThat(commands).extracting(Message::type).containsExactly("ReserveFunds", "BookTrade");
        JsonNode book = commands.get(1).payload();
        assertThat(book.path("customerId").asString()).isEqualTo("alice");
        assertThat(book.path("metal").asString()).isEqualTo("XAU");
        assertThat(book.path("grams").decimalValue()).isEqualByComparingTo("10.0000");
        assertThat(book.path("amountEur").decimalValue()).isEqualByComparingTo("969.30");
        LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders"))
                .withRequestBody(matchingJsonPath("$.clientRef", com.github.tomakehurst.wiremock.client.WireMock
                        .equalTo(orderId.toString()))));
        assertThat(orderStatus("alice", orderId)).isEqualTo("HEDGED");

        ledgerReplies(UUID.randomUUID(), "alice", "TradeBooked",
                Map.of("orderId", orderId, "transactionId", UUID.randomUUID()));

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("FILLED"));
        assertThat(messages("trading.events", orderId, 1, Duration.ofSeconds(15)))
                .extracting(Message::type).containsExactly("OrderFilled");
    }

    @Test
    void rejectedReservationRejectsTheOrder() {
        liquidityProviderFills();
        commands(1);

        ledgerReplies(UUID.randomUUID(), "alice", "ReservationRejected",
                Map.of("orderId", orderId, "reason", "INSUFFICIENT_FUNDS"));

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", orderId).equals("REJECTED"));
        List<Message> events = messages("trading.events", orderId, 1, Duration.ofSeconds(15));
        assertThat(events).extracting(Message::type).containsExactly("OrderRejected");
        assertThat(events.getFirst().payload().path("reason").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        LIQUIDITY_PROVIDER.verify(0, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void duplicateFundsReservedHedgesOnce() {
        liquidityProviderFills();
        commands(1);
        UUID replyId = UUID.randomUUID();

        fundsReserved(replyId);
        fundsReserved(replyId);

        assertThat(commands(2)).extracting(Message::type).containsExactly("ReserveFunds", "BookTrade");
        assertThat(commands(Integer.MAX_VALUE, Duration.ofSeconds(3))).hasSize(2);
        LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void failedHedgeLeavesTheOrderFundsReserved() {
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).willReturn(aResponse().withStatus(500)));
        commands(1);

        fundsReserved(UUID.randomUUID());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders"))));
        assertThat(commands(Integer.MAX_VALUE, Duration.ofSeconds(3))).extracting(Message::type)
                .containsExactly("ReserveFunds");
        assertThat(orderStatus("alice", orderId)).isEqualTo("FUNDS_RESERVED");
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

    private static void liquidityProviderFills() {
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"fillId":"%s","clientRef":"ignored","metal":"XAU","side":"BUY","grams":10.0000,
                         "pricePerGram":96.47,"status":"FILLED"}
                        """.formatted(UUID.randomUUID()))));
    }
}
