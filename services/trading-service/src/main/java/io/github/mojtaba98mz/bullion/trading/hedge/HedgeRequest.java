package io.github.mojtaba98mz.bullion.trading.hedge;

import java.math.BigDecimal;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

/** @param clientRef the order id: the provider returns the original fill when it sees the same reference again */
public record HedgeRequest(UUID clientRef, Metal metal, Side side, BigDecimal grams) {
}
