package io.github.mojtaba98mz.bullion.trading.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import tools.jackson.databind.JsonNode;

class QuoteApiIntegrationTest extends IntegrationTestSupport {

    @Test
    void quoteIsPricedFromTheLatestTickAndExpiresInTenSeconds() {
        tick(Metal.XAU, "96.4500");

        ResponseEntity<JsonNode> response = quote("alice", "XAU", "BUY", "10");

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        JsonNode body = response.getBody();
        assertThat(body.path("quoteId").asString()).isNotBlank();
        assertThat(body.path("metal").asString()).isEqualTo("XAU");
        assertThat(body.path("side").asString()).isEqualTo("BUY");
        assertThat(body.path("grams").decimalValue()).isEqualByComparingTo("10");
        assertThat(body.path("pricePerGram").decimalValue()).isEqualByComparingTo("96.93");
        assertThat(body.path("total").decimalValue()).isEqualByComparingTo("969.30");
        assertThat(body.path("currency").asString()).isEqualTo("EUR");
        assertThat(Instant.parse(body.path("expiresAt").asString()))
                .isEqualTo(clock.instant().plus(Duration.ofSeconds(10)));
    }

    @Test
    void quoteIsRefusedBeforeAnyPriceArrivedOrWhenThePriceIsStale() {
        assertThatThrownBy(() -> quote("alice", "XAG", "BUY", "1"))
                .isInstanceOf(HttpServerErrorException.ServiceUnavailable.class);

        tick(Metal.XAU, "96.4500");
        clock.advance(Duration.ofSeconds(6));

        assertThatThrownBy(() -> quote("alice", "XAU", "BUY", "1"))
                .isInstanceOf(HttpServerErrorException.ServiceUnavailable.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.00001", "10000.0001"})
    void quoteRejectsNonPositiveOrOverPreciseGrams(String grams) {
        tick(Metal.XAU, "96.4500");

        assertThatThrownBy(() -> quote("alice", "XAU", "BUY", grams))
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
    }

    @Test
    void quoteWhoseTotalRoundsToZeroIsRejected() {
        tick(Metal.XAU, "0.4000");

        assertThatThrownBy(() -> quote("alice", "XAU", "BUY", "0.0001"))
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
    }

    @Test
    void aFutureDatedTickIsIgnored() {
        publishTick(Metal.XAU, "96.4500", clock.instant().plus(Duration.ofHours(1)));
        tick(Metal.XAU, "120.0000");

        assertThat(quote("alice", "XAU", "BUY", "1").getBody().path("pricePerGram").decimalValue())
                .isEqualByComparingTo("120.60");
    }

    @Test
    void sellQuoteIsPricedBelowTheMid() {
        tick(Metal.XAU, "96.4500");

        ResponseEntity<JsonNode> response = quote("alice", "XAU", "SELL", "2.5");

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getBody().path("side").asString()).isEqualTo("SELL");
        assertThat(response.getBody().path("pricePerGram").decimalValue()).isEqualByComparingTo("95.97");
        assertThat(response.getBody().path("total").decimalValue()).isEqualByComparingTo("239.93");
    }

    private ResponseEntity<JsonNode> quote(String customer, String metal, String side, String grams) {
        return api().post().uri("/api/v1/customers/{customer}/quotes", customer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("metal", metal, "side", side, "grams", new BigDecimal(grams)))
                .retrieve()
                .toEntity(JsonNode.class);
    }
}
