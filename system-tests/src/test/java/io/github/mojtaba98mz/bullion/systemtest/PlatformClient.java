package io.github.mojtaba98mz.bullion.systemtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import tools.jackson.databind.JsonNode;

/** The platform's public APIs, as a client sees them. */
final class PlatformClient {

    static final String LEDGER = "http://localhost:8082";
    static final String TRADING = "http://localhost:8083";

    private PlatformClient() {
    }

    static void deposit(String customer, String eur) {
        Http.Response response = Http.post(LEDGER + "/api/v1/customers/" + customer + "/deposits",
                Map.of("amountEur", new BigDecimal(eur)), "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(response.status()).as("deposit for " + customer).isEqualTo(201);
    }

    /** Retries until a price is available (ticks start a few seconds after the stack). */
    static UUID quote(String customer, String metal, String side, String grams) {
        AtomicReference<JsonNode> quote = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500)).until(() -> {
            Http.Response response = Http.post(TRADING + "/api/v1/customers/" + customer + "/quotes",
                    Map.of("metal", metal, "side", side, "grams", new BigDecimal(grams)));
            quote.set(response.body());
            return response.status() == 201;
        });
        return UUID.fromString(quote.get().path("quoteId").asString());
    }

    static UUID place(String customer, UUID quoteId) {
        Http.Response response = Http.post(TRADING + "/api/v1/customers/" + customer + "/orders",
                Map.of("quoteId", quoteId), "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(response.status()).as("order for " + customer + ": " + response.body()).isEqualTo(202);
        return UUID.fromString(response.body().path("orderId").asString());
    }

    static UUID buy(String customer, String metal, String grams) {
        return place(customer, quote(customer, metal, "BUY", grams));
    }

    static UUID sell(String customer, String metal, String grams) {
        return place(customer, quote(customer, metal, "SELL", grams));
    }

    static JsonNode order(String customer, UUID orderId) {
        return Http.get(TRADING + "/api/v1/customers/" + customer + "/orders/" + orderId).body();
    }

    static String status(String customer, UUID orderId) {
        return order(customer, orderId).path("status").asString();
    }

    static JsonNode awaitFinal(String customer, UUID orderId, Duration timeout) {
        await().atMost(timeout).pollInterval(Duration.ofMillis(500)).ignoreExceptions().until(() -> {
            String status = status(customer, orderId);
            return "FILLED".equals(status) || "REJECTED".equals(status);
        });
        return order(customer, orderId);
    }

    static void awaitStatus(String customer, UUID orderId, String status, Duration timeout) {
        await().atMost(timeout).pollInterval(Duration.ofMillis(200)).ignoreExceptions().until(() -> status.equals(status(customer, orderId)));
    }

    /** asset → balance */
    static Map<String, BigDecimal> balances(String customer) {
        return read(customer, "balance");
    }

    /** asset → available balance */
    static Map<String, BigDecimal> available(String customer) {
        return read(customer, "available");
    }

    private static Map<String, BigDecimal> read(String customer, String field) {
        Map<String, BigDecimal> result = new HashMap<>();
        Http.get(LEDGER + "/api/v1/customers/" + customer + "/balances").body()
                .forEach(b -> result.put(b.path("asset").asString(), new BigDecimal(b.path(field).asString())));
        return result;
    }
}
