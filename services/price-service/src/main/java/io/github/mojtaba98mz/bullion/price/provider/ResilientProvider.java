package io.github.mojtaba98mz.bullion.price.provider;

import java.util.function.Supplier;

import io.github.mojtaba98mz.bullion.price.price.Metal;
import io.github.mojtaba98mz.bullion.price.price.SpotPrice;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;

/**
 * A provider with its own retry and circuit breaker.
 *
 * <p>Order matters: retry is the outer layer and the circuit breaker the inner one, so every attempt is recorded
 * by the breaker, and once it opens the {@code CallNotPermittedException} is not retried - the call fails in
 * microseconds and the chain moves on to the next provider.
 */
public class ResilientProvider {

    private final PriceProvider delegate;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;

    public ResilientProvider(PriceProvider delegate, CircuitBreaker circuitBreaker, Retry retry) {
        this.delegate = delegate;
        this.circuitBreaker = circuitBreaker;
        this.retry = retry;
    }

    public String name() {
        return delegate.name();
    }

    public SpotPrice fetch(Metal metal) {
        Supplier<SpotPrice> call = () -> delegate.fetch(metal);
        return Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, call)).get();
    }

    public CircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }
}
