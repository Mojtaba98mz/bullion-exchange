package io.github.mojtaba98mz.bullion.sim.lp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LookupAndPositionsTest.Clocks.class)
class LookupAndPositionsTest {

    @TestConfiguration
    static class Clocks {

        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    record LpOrder(UUID clientRef, String metal, String side, BigDecimal grams, String status, String reason,
                   UUID fillId, BigDecimal pricePerGram) {
    }

    @LocalServerPort
    int port;

    @Autowired
    TestClock clock;

    @AfterEach
    void reset() {
        clock.reset();
        client().delete().uri("/admin/faults").retrieve().toBodilessEntity();
    }

    @Test
    void orderArrivingAfterItsValidityIsRejectedAsExpired() {
        LpOrder order = place(UUID.randomUUID(), "BUY", "1", Instant.now().minusSeconds(1));

        assertThat(order.status()).isEqualTo("REJECTED");
        assertThat(order.reason()).isEqualTo("EXPIRED");
        assertThat(order.fillId()).isNull();
        assertThat(order.pricePerGram()).isNull();
    }

    @Test
    void lateDuplicateOfAFilledOrderStillAnswersFilled() {
        UUID ref = UUID.randomUUID();
        Instant validUntil = Instant.now().plusSeconds(30);
        LpOrder first = place(ref, "BUY", "1", validUntil);

        clock.advance(Duration.ofMinutes(5));
        LpOrder late = place(ref, "BUY", "1", validUntil);

        assertThat(first.status()).isEqualTo("FILLED");
        assertThat(late.status()).isEqualTo("FILLED");
        assertThat(late.fillId()).isEqualTo(first.fillId());
    }

    @Test
    void lookupReturnsTheOrderOr404() {
        UUID ref = UUID.randomUUID();
        LpOrder placed = place(ref, "BUY", "2", Instant.now().plusSeconds(30));

        LpOrder found = client().get().uri("/v1/orders/{ref}", ref).retrieve().body(LpOrder.class);

        assertThat(found).isEqualTo(placed);
        assertThatThrownBy(() -> client().get().uri("/v1/orders/{ref}", UUID.randomUUID()).retrieve()
                .toBodilessEntity()).isInstanceOf(HttpClientErrorException.NotFound.class);
    }

    @Test
    void scriptedRejectionRejectsOnlyTheNextOrders() {
        client().post().uri("/admin/faults").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("rejectNext", 1)).retrieve().toBodilessEntity();

        LpOrder first = place(UUID.randomUUID(), "BUY", "1", Instant.now().plusSeconds(30));
        LpOrder second = place(UUID.randomUUID(), "BUY", "1", Instant.now().plusSeconds(30));

        assertThat(first.status()).isEqualTo("REJECTED");
        assertThat(first.reason()).isEqualTo("SCRIPTED");
        assertThat(second.status()).isEqualTo("FILLED");
    }

    @Test
    void positionsNetFilledBuysAgainstSells() {
        Map<String, JsonNode> before = positions();

        LpOrder buy = place(UUID.randomUUID(), "BUY", "10", Instant.now().plusSeconds(30));
        LpOrder sell = place(UUID.randomUUID(), "SELL", "4", Instant.now().plusSeconds(30));
        place(UUID.randomUUID(), "BUY", "5", Instant.now().minusSeconds(1));

        Map<String, JsonNode> after = positions();
        BigDecimal grams = after.get("XAU").path("grams").decimalValue()
                .subtract(before.get("XAU").path("grams").decimalValue());
        BigDecimal eurOwed = after.get("XAU").path("eurOwed").decimalValue()
                .subtract(before.get("XAU").path("eurOwed").decimalValue());
        BigDecimal expectedEur = buy.pricePerGram().multiply(new BigDecimal("10")).setScale(2, RoundingMode.HALF_UP)
                .subtract(sell.pricePerGram().multiply(new BigDecimal("4")).setScale(2, RoundingMode.HALF_UP));
        assertThat(grams).isEqualByComparingTo("6");
        assertThat(eurOwed).isEqualByComparingTo(expectedEur);
        assertThat(after).containsKeys("XAU", "XAG");
    }

    private Map<String, JsonNode> positions() {
        JsonNode body = client().get().uri("/v1/positions").retrieve().body(JsonNode.class);
        Map<String, JsonNode> byMetal = new java.util.HashMap<>();
        body.forEach(p -> byMetal.put(p.path("metal").asString(), p));
        return byMetal;
    }

    private LpOrder place(UUID ref, String side, String grams, Instant validUntil) {
        return client().post().uri("/v1/orders").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("clientRef", ref, "metal", "XAU", "side", side, "grams", new BigDecimal(grams),
                        "validUntil", validUntil))
                .retrieve().body(LpOrder.class);
    }

    private RestClient client() {
        return RestClient.create("http://localhost:" + port);
    }
}
