package io.github.mojtaba98mz.bullion.trading.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

/**
 * @param hedgeValidUntil   the LP must not fill the hedge after this instant
 * @param rejectReason      set when the order is (being) rejected
 * @param hedgePricePerGram set once the hedge filled
 * @param createdAt         when the order was placed
 */
public record Order(UUID id, String customerId, UUID quoteId, String idempotencyKey, Metal metal, Side side,
                    BigDecimal grams, BigDecimal total, OrderStatus status, Instant hedgeValidUntil,
                    RejectReason rejectReason, BigDecimal hedgePricePerGram, Instant createdAt) {
}
