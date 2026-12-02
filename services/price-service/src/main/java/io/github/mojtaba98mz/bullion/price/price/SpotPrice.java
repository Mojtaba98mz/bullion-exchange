package io.github.mojtaba98mz.bullion.price.price;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A spot price as reported by one provider.
 *
 * @param observedAt when the provider says the price was observed - not when we fetched it
 */
public record SpotPrice(Metal metal, BigDecimal pricePerOunce, String currency, String provider, Instant observedAt) {
}
