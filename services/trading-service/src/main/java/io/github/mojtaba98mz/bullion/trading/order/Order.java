package io.github.mojtaba98mz.bullion.trading.order;

import java.math.BigDecimal;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

public record Order(UUID id, String customerId, UUID quoteId, String idempotencyKey, Metal metal, Side side,
                    BigDecimal grams, BigDecimal total, OrderStatus status) {
}
