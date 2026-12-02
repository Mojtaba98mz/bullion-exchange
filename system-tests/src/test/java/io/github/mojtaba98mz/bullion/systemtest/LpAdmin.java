package io.github.mojtaba98mz.bullion.systemtest;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/** The liquidity provider simulator: its fault scripting and what it says the house holds with it. */
final class LpAdmin {

    record Position(BigDecimal grams, BigDecimal eurOwed) {
    }

    static final String LP = "http://localhost:9003";

    private LpAdmin() {
    }

    static void rejectNext(int count) {
        Http.post(LP + "/admin/faults", Map.of("rejectNext", count));
    }

    static void clearFaults() {
        Http.delete(LP + "/admin/faults");
    }

    /** metal → position */
    static Map<String, Position> positions() {
        Map<String, Position> positions = new HashMap<>();
        Http.get(LP + "/v1/positions").body().forEach(p -> positions.put(p.path("metal").asString(),
                new Position(new BigDecimal(p.path("grams").asString()), new BigDecimal(p.path("eurOwed").asString()))));
        return positions;
    }

    /** The LP's record of a hedge, if it ever received it. */
    static Optional<JsonNode> order(UUID clientRef) {
        Http.Response response = Http.get(LP + "/v1/orders/" + clientRef);
        return response.status() == 200 ? Optional.of(response.body()) : Optional.empty();
    }
}
