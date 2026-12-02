package io.github.mojtaba98mz.bullion.trading.messages;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

/** Event: the customer now owns the metal. Own copy of the contract; field names must match the other side. */
public record OrderFilled(UUID orderId, String customerId, Metal metal, Side side, BigDecimal grams, BigDecimal total, Instant filledAt) {
}
