package io.github.mojtaba98mz.bullion.trading.hedge;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

/**
 * @param clientRef  the order id: the LP returns the original order when it sees the same reference again
 * @param validUntil the LP rejects the request if it processes it after this instant
 */
public record HedgeRequest(UUID clientRef, Metal metal, Side side, BigDecimal grams, Instant validUntil) {
}
