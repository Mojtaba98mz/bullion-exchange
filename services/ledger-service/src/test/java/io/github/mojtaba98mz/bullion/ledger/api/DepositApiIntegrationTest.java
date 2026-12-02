package io.github.mojtaba98mz.bullion.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Map;

import io.github.mojtaba98mz.bullion.ledger.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.JsonNode;

class DepositApiIntegrationTest extends IntegrationTestSupport {

    @Test
    void depositWithTheSameIdempotencyKeyCreditsOnce() {
        ResponseEntity<JsonNode> first = deposit("dep-key-1", "1000.00");
        ResponseEntity<JsonNode> second = deposit("dep-key-1", "1000.00");

        assertThat(first.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(second.getBody().path("transactionId").asString())
                .isEqualTo(first.getBody().path("transactionId").asString());

        JsonNode balances = api().get().uri("/api/v1/customers/frank/balances").retrieve().body(JsonNode.class);
        JsonNode eur = balances.valueStream().filter(b -> b.path("asset").asString().equals("EUR")).findFirst()
                .orElseThrow();
        assertThat(eur.path("balance").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(eur.path("available").decimalValue()).isEqualByComparingTo("1000.00");
    }

    @Test
    void depositWithoutIdempotencyKeyIsBadRequest() {
        assertThatThrownBy(() -> api().post().uri("/api/v1/customers/frank/deposits")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amountEur", new BigDecimal("10.00")))
                .retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
    }

    private ResponseEntity<JsonNode> deposit(String key, String amount) {
        return api().post().uri("/api/v1/customers/frank/deposits")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amountEur", new BigDecimal(amount)))
                .retrieve()
                .toEntity(JsonNode.class);
    }
}
