package io.github.mojtaba98mz.bullion.trading.order;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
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
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** A sell mirrors a buy: it reserves metal, hedges SELL at the LP, and books SELL. The test plays the ledger. */
@TestPropertySource(properties = "trading.recovery.enabled=false")
class SellFlowIntegrationTest extends IntegrationTestSupport {

    @Test
    void sellOrderReservesMetalHedgesAndBooks() {
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).willReturn(BuyFlowIntegrationTest.fill()));
        tick(Metal.XAU, "96.4500");
        JsonNode placed = placeOrder("alice", quote("alice", Metal.XAU, "SELL", "2.5"), "key-" + UUID.randomUUID())
                .getBody();
        UUID order = UUID.fromString(placed.path("orderId").asString());

        List<Message> first = messages("ledger.commands", order, 1, Duration.ofSeconds(15));
        assertThat(first).extracting(Message::type).containsExactly("ReserveFunds");
        assertThat(first.getFirst().payload().path("asset").asString()).isEqualTo("XAU");
        assertThat(first.getFirst().payload().path("amount").decimalValue()).isEqualByComparingTo("2.5000");

        ledgerReplies(UUID.randomUUID(), "alice", "FundsReserved", Map.of("orderId", order, "holdId", UUID.randomUUID()));

        List<Message> commands = messages("ledger.commands", order, 2, Duration.ofSeconds(15));
        assertThat(commands).extracting(Message::type).containsExactly("ReserveFunds", "BookTrade");
        JsonNode book = commands.get(1).payload();
        assertThat(book.path("side").asString()).isEqualTo("SELL");
        assertThat(book.path("grams").decimalValue()).isEqualByComparingTo("2.5000");
        assertThat(book.path("amountEur").decimalValue()).isEqualByComparingTo("239.93");
        LIQUIDITY_PROVIDER.verify(1, postRequestedFor(urlEqualTo("/v1/orders"))
                .withRequestBody(matchingJsonPath("$.side", equalTo("SELL"))));

        ledgerReplies(UUID.randomUUID(), "alice", "TradeBooked", Map.of("orderId", order, "transactionId", UUID.randomUUID()));

        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", order).equals("FILLED"));
    }
}
