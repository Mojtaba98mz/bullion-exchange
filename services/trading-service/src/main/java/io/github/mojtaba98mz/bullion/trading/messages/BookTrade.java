package io.github.mojtaba98mz.bullion.trading.messages;

import java.math.BigDecimal;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

/** Command to ledger-service: settle the hedged buy. Own copy of the contract; field names must match the other side. */
public record BookTrade(UUID orderId, String customerId, Side side, Metal metal, BigDecimal grams, BigDecimal amountEur,
                        BigDecimal hedgePricePerGram) {
}
