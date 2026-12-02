package io.github.mojtaba98mz.bullion.price.api;

import java.math.BigDecimal;
import java.time.Instant;

import io.github.mojtaba98mz.bullion.price.price.Metal;
import io.github.mojtaba98mz.bullion.price.price.PriceResult;

public record PriceResponse(
        Metal metal,
        BigDecimal pricePerOunce,
        String currency,
        String provider,
        Instant observedAt,
        boolean stale) {

    static PriceResponse from(PriceResult result) {
        return new PriceResponse(
                result.spotPrice().metal(),
                result.spotPrice().pricePerOunce(),
                result.spotPrice().currency(),
                result.spotPrice().provider(),
                result.spotPrice().observedAt(),
                result.stale());
    }
}
