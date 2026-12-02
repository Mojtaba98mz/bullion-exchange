package io.github.mojtaba98mz.bullion.price.provider;

import java.math.BigDecimal;
import java.time.Instant;

import io.github.mojtaba98mz.bullion.price.price.Metal;
import io.github.mojtaba98mz.bullion.price.price.SpotPrice;
import org.springframework.web.client.RestClient;

/**
 * Calls {@code GET {base-url}/v1/spot/{metal}} on an upstream price API.
 * Connect and read timeouts are set on the {@link RestClient}: without them, a hanging provider holds a request
 * thread forever and retries and circuit breakers never get a failure to react to.
 */
public class HttpPriceProvider implements PriceProvider {

    private final String name;
    private final RestClient client;

    public HttpPriceProvider(String name, RestClient client) {
        this.name = name;
        this.client = client;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public SpotPrice fetch(Metal metal) {
        SpotPriceResponse response = client.get()
                .uri("/v1/spot/{metal}", metal.name())
                .retrieve()
                .body(SpotPriceResponse.class);
        if (response == null || response.price() == null || response.timestamp() == null) {
            throw new InvalidProviderResponseException(name, metal);
        }
        return new SpotPrice(metal, response.price(), response.currency(), name, response.timestamp());
    }

    public record SpotPriceResponse(String metal, BigDecimal price, String currency, Instant timestamp) {
    }
}
