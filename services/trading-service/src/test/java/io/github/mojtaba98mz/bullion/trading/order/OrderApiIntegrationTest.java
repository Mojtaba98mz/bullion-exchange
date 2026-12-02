package io.github.mojtaba98mz.bullion.trading.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.JsonNode;

class OrderApiIntegrationTest extends IntegrationTestSupport {

    @BeforeEach
    void freshPrice() {
        tick(Metal.XAU, "96.4500");
    }

    @Test
    void sameIdempotencyKeyReturnsTheSameOrder() {
        UUID quote = quote("alice", Metal.XAU, "1");

        ResponseEntity<JsonNode> first = placeOrder("alice", quote, "k-same");
        ResponseEntity<JsonNode> second = placeOrder("alice", quote, "k-same");

        assertThat(first.getStatusCode().value()).isEqualTo(202);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        String orderId = first.getBody().path("orderId").asString();
        assertThat(second.getBody().path("orderId").asString()).isEqualTo(orderId);
        assertThat(messages("ledger.commands", UUID.fromString(orderId), Integer.MAX_VALUE, Duration.ofSeconds(3)))
                .hasSize(1);
    }

    @Test
    void expiredQuoteCannotBeOrdered() {
        UUID quote = quote("alice", Metal.XAU, "1");
        clock.advance(Duration.ofSeconds(11));

        assertThatThrownBy(() -> placeOrder("alice", quote, "k-expired"))
                .isInstanceOf(HttpClientErrorException.Conflict.class);
    }

    @Test
    void cannotOrderAnotherCustomersQuote() {
        UUID quote = quote("alice", Metal.XAU, "1");

        assertThatThrownBy(() -> placeOrder("bob", quote, "k-bob"))
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }

    @Test
    void aQuoteCanBeOrderedOnlyOnce() {
        UUID quote = quote("alice", Metal.XAU, "1");

        assertThat(placeOrder("alice", quote, "k-once-1").getStatusCode().value()).isEqualTo(202);
        assertThatThrownBy(() -> placeOrder("alice", quote, "k-once-2"))
                .isInstanceOf(HttpClientErrorException.Conflict.class);
    }

    @Test
    void sameKeyForADifferentQuoteIsRejected() {
        UUID quoteA = quote("alice", Metal.XAU, "1");
        UUID quoteB = quote("alice", Metal.XAU, "2");

        placeOrder("alice", quoteA, "k-reuse");

        assertThatThrownBy(() -> placeOrder("alice", quoteB, "k-reuse"))
                .isInstanceOf(HttpClientErrorException.UnprocessableContent.class);
    }

    @Test
    void twoCustomersMayUseTheSameIdempotencyKey() {
        UUID aliceQuote = quote("alice", Metal.XAU, "1");
        UUID bobQuote = quote("bob", Metal.XAU, "1");

        assertThat(placeOrder("alice", aliceQuote, "order-1").getStatusCode().value()).isEqualTo(202);
        assertThat(placeOrder("bob", bobQuote, "order-1").getStatusCode().value()).isEqualTo(202);
    }

    @Test
    void orderWithoutIdempotencyKeyIsBadRequest() {
        UUID quote = quote("alice", Metal.XAU, "1");

        assertThatThrownBy(() -> api().post().uri("/api/v1/customers/alice/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("quoteId", quote))
                .retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
    }
}
