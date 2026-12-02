package io.github.mojtaba98mz.bullion.price.config;

import java.time.Clock;

import io.github.mojtaba98mz.bullion.price.provider.HttpPriceProvider;
import io.github.mojtaba98mz.bullion.price.provider.InvalidProviderResponseException;
import io.github.mojtaba98mz.bullion.price.provider.ProviderChain;
import io.github.mojtaba98mz.bullion.price.provider.ResilientProvider;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@Configuration
class ResilienceConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    CircuitBreakerRegistry circuitBreakerRegistry(PriceFeedProperties properties) {
        PriceFeedProperties.Resilience r = properties.resilience();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(r.slidingWindowSize())
                .minimumNumberOfCalls(r.minimumNumberOfCalls())
                .failureRateThreshold(r.failureRateThreshold())
                .waitDurationInOpenState(r.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(2)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    @Bean
    RetryRegistry retryRegistry(PriceFeedProperties properties) {
        PriceFeedProperties.Resilience r = properties.resilience();
        RetryConfig config = RetryConfig.custom()
                .maxAttempts(r.retryMaxAttempts())
                // Exponential backoff with jitter: retries from many instances spread out instead of
                // arriving at a struggling provider in synchronized waves.
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        r.retryInitialBackoff().toMillis(), 2.0, 0.5))
                .retryOnException(ResilienceConfig::isTransient)
                .build();
        return RetryRegistry.of(config);
    }

    /**
     * Only failures that a second attempt could fix are retried. A 4xx, an unusable body or an open breaker
     * will fail the same way again, so retrying them only adds latency and load.
     */
    static boolean isTransient(Throwable e) {
        return !(e instanceof HttpClientErrorException
                || e instanceof InvalidProviderResponseException
                || e instanceof CallNotPermittedException);
    }

    @Bean
    TaggedCircuitBreakerMetrics circuitBreakerMetrics(CircuitBreakerRegistry registry) {
        return TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry);
    }

    @Bean
    TaggedRetryMetrics retryMetrics(RetryRegistry registry) {
        return TaggedRetryMetrics.ofRetryRegistry(registry);
    }

    @Bean
    ProviderChain providerChain(PriceFeedProperties properties, RestClient.Builder restClientBuilder,
                                CircuitBreakerRegistry circuitBreakers, RetryRegistry retries) {
        return new ProviderChain(properties.providers().stream()
                .map(p -> new ResilientProvider(
                        new HttpPriceProvider(p.name(), restClient(restClientBuilder, p)),
                        circuitBreakers.circuitBreaker(p.name()),
                        retries.retry(p.name())))
                .toList());
    }

    private static RestClient restClient(RestClient.Builder builder, PriceFeedProperties.Provider provider) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(provider.connectTimeout());
        requestFactory.setReadTimeout(provider.readTimeout());
        return builder.clone()
                .baseUrl(provider.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }
}
