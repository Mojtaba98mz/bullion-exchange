package io.github.mojtaba98mz.bullion.sim.marketdata;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Component;

/**
 * Each read moves the price by a random step of at most 0.05 %, and the price never leaves a 5 % band around its
 * base, so it looks alive without ever drifting somewhere absurd.
 */
@Component
class RandomWalkPrices {

    private static final double MAX_STEP = 0.0005;
    private static final double BAND = 0.05;

    private final Map<String, BigDecimal> base;
    private final Map<String, Double> current = new ConcurrentHashMap<>();

    RandomWalkPrices(MarketDataSimulatorApplication.SimProperties properties) {
        this.base = Map.copyOf(properties.basePrices());
        base.forEach((metal, price) -> current.put(metal, price.doubleValue()));
    }

    Optional<BigDecimal> next(String metal) {
        BigDecimal basePrice = base.get(metal);
        if (basePrice == null) {
            return Optional.empty();
        }
        double low = basePrice.doubleValue() * (1 - BAND);
        double high = basePrice.doubleValue() * (1 + BAND);
        double price = current.compute(metal, (m, p) -> {
            double step = ThreadLocalRandom.current().nextDouble(-MAX_STEP, MAX_STEP);
            return Math.clamp(p * (1 + step), low, high);
        });
        return Optional.of(BigDecimal.valueOf(price).setScale(2, RoundingMode.HALF_UP));
    }
}
