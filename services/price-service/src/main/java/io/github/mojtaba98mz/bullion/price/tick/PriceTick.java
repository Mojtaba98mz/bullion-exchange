package io.github.mojtaba98mz.bullion.price.tick;

import java.math.BigDecimal;
import java.time.Instant;

import io.github.mojtaba98mz.bullion.price.price.Metal;

/**
 * A fresh spot price converted to the platform's unit, published on {@code prices.ticks}.
 *
 * @param pricePerGram mid price per gram, 4 decimals
 * @param source       the provider that supplied it
 * @param observedAt   when the provider observed the price
 */
public record PriceTick(Metal metal, BigDecimal pricePerGram, String currency, String source, Instant observedAt) {
}
