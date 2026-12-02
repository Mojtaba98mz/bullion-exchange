package io.github.mojtaba98mz.bullion.trading.price;

import java.math.BigDecimal;
import java.time.Instant;

/** trading-service's own copy of price-service's tick contract. */
public record PriceTick(Metal metal, BigDecimal pricePerGram, String currency, String source, Instant observedAt) {
}
