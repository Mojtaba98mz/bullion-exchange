package io.github.mojtaba98mz.bullion.price.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param providers      upstream providers in priority order
 * @param maxStaleness   oldest last-known price we are still willing to serve when every provider is down
 * @param cacheRetention how long the last-known price is kept in Redis at all
 */
@ConfigurationProperties("pricefeed")
public record PriceFeedProperties(
        List<Provider> providers,
        @DefaultValue("15m") Duration maxStaleness,
        @DefaultValue("24h") Duration cacheRetention,
        @DefaultValue Resilience resilience) {

    public record Provider(
            String name,
            String baseUrl,
            @DefaultValue("500ms") Duration connectTimeout,
            @DefaultValue("1s") Duration readTimeout) {
    }

    /**
     * Shared by every provider; each provider still gets its own breaker and retry instance.
     */
    public record Resilience(
            @DefaultValue("50") float failureRateThreshold,
            @DefaultValue("10") int slidingWindowSize,
            @DefaultValue("5") int minimumNumberOfCalls,
            @DefaultValue("30s") Duration waitDurationInOpenState,
            @DefaultValue("3") int retryMaxAttempts,
            @DefaultValue("100ms") Duration retryInitialBackoff) {
    }
}
