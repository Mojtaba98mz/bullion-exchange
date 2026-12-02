package io.github.mojtaba98mz.bullion.trading.hedge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.order.RejectReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Talks to the liquidity provider and says what each answer means (design m2 §5). Never throws: a timeout, a 5xx or
 * an answer that does not match the order is {@link HedgeOutcome.Unknown} — resolved later by asking — never a
 * failure.
 *
 * <p>Built from Boot's {@link RestClient.Builder}, so every call is a client span in the order's trace.
 */
@Component
public class LiquidityProviderClient {

    private static final Logger log = LoggerFactory.getLogger(LiquidityProviderClient.class);

    private final RestClient client;
    private final JsonMapper json;

    public LiquidityProviderClient(RestClient.Builder builder, TradingProperties properties, JsonMapper json) {
        TradingProperties.LiquidityProvider lp = properties.liquidityProvider();
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(lp.connectTimeout());
        requestFactory.setReadTimeout(lp.readTimeout());
        this.client = builder.clone().baseUrl(lp.baseUrl()).requestFactory(requestFactory).build();
        this.json = json;
    }

    public HedgeOutcome hedge(HedgeRequest request) {
        try {
            return client.post().uri("/v1/orders")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange((req, response) -> classifyPlacement(response, request));
        } catch (RuntimeException e) {
            return unknown(request, e.toString());
        }
    }

    /**
     * Asks the LP what became of a hedge sent earlier. Only two answers count: the order (2xx) or "never seen" (404).
     * Anything else — a 400 included — says the lookup failed, not the hedge: unknown, ask again later.
     */
    public HedgeOutcome lookup(HedgeRequest expected) {
        try {
            return client.get().uri("/v1/orders/{clientRef}", expected.clientRef())
                    .exchange((req, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == 404) {
                            return new HedgeOutcome.NotFound();
                        }
                        if (response.getStatusCode().is2xxSuccessful()) {
                            return fromBody(new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8),
                                    expected);
                        }
                        return unknown(expected, "lookup answered HTTP " + status);
                    });
        } catch (RuntimeException e) {
            return unknown(expected, e.toString());
        }
    }

    private HedgeOutcome classifyPlacement(ClientHttpResponse response, HedgeRequest expected) throws IOException {
        HttpStatusCode status = response.getStatusCode();
        if (status.is2xxSuccessful()) {
            return fromBody(new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8), expected);
        }
        if (status.value() == 400 || status.value() == 422) {
            return new HedgeOutcome.Rejected(RejectReason.HEDGE_REJECTED);
        }
        return unknown(expected, "HTTP " + status.value());
    }

    private HedgeOutcome fromBody(String body, HedgeRequest expected) {
        JsonNode order;
        try {
            order = json.readTree(body);
        } catch (RuntimeException e) {
            return unknown(expected, "unreadable answer");
        }
        if (order == null || !order.isObject()) {
            return unknown(expected, "empty answer");
        }
        String status = order.path("status").asString("");
        if ("REJECTED".equals(status)) {
            return new HedgeOutcome.Rejected("EXPIRED".equals(order.path("reason").asString(""))
                    ? RejectReason.HEDGE_EXPIRED : RejectReason.HEDGE_REJECTED);
        }
        if ("FILLED".equals(status) && matches(order, expected) && order.path("pricePerGram").isNumber()) {
            return new HedgeOutcome.Filled(order.path("fillId").asString(""), order.path("pricePerGram").decimalValue());
        }
        return unknown(expected, "answer does not match the order: " + body);
    }

    private static boolean matches(JsonNode order, HedgeRequest expected) {
        return expected.clientRef().toString().equals(order.path("clientRef").asString(""))
                && expected.metal().name().equals(order.path("metal").asString(""))
                && expected.side().name().equals(order.path("side").asString(""))
                && order.path("grams").isNumber()
                && order.path("grams").decimalValue().compareTo(expected.grams()) == 0;
    }

    private static HedgeOutcome unknown(HedgeRequest request, String cause) {
        log.warn("Hedge for order {} has no usable answer: {}", request.clientRef(), cause);
        return new HedgeOutcome.Unknown(cause);
    }
}
