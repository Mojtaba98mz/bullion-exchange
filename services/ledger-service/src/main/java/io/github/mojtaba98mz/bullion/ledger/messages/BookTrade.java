package io.github.mojtaba98mz.bullion.ledger.messages;

import java.math.BigDecimal;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.account.Asset;

/**
 * Command: settle a hedged trade — capture the order's hold and move money and metal between the customer, the LP
 * and the house's P&L.
 *
 * @param amountEur         the quote total the customer pays (BUY) or receives (SELL)
 * @param hedgePricePerGram what the LP filled the house's hedge at
 */
public record BookTrade(UUID orderId, String customerId, Side side, Asset metal, BigDecimal grams,
                        BigDecimal amountEur, BigDecimal hedgePricePerGram) {
}
