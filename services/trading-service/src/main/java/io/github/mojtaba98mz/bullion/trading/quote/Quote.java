package io.github.mojtaba98mz.bullion.trading.quote;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;

public record Quote(UUID id, String customerId, Metal metal, Side side, BigDecimal grams, BigDecimal pricePerGram,
                    BigDecimal total, Instant expiresAt) {
}
