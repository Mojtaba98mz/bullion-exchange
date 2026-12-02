package io.github.mojtaba98mz.bullion.trading.hedge;

import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Places the house's offsetting trade at the liquidity provider. Built from Boot's {@link RestClient.Builder}, so
 * every call is a client span in the order's trace. Timeouts are explicit: a hanging provider must not hold the
 * saga forever.
 */
@Component
public class LiquidityProviderClient {

    private final RestClient client;

    public LiquidityProviderClient(RestClient.Builder builder, TradingProperties properties) {
        TradingProperties.LiquidityProvider lp = properties.liquidityProvider();
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(lp.connectTimeout());
        requestFactory.setReadTimeout(lp.readTimeout());
        this.client = builder.clone().baseUrl(lp.baseUrl()).requestFactory(requestFactory).build();
    }

    /** @throws org.springframework.web.client.RestClientException if the provider fails or does not answer */
    public HedgeFill hedge(HedgeRequest request) {
        return client.post()
                .uri("/v1/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(HedgeFill.class);
    }
}
