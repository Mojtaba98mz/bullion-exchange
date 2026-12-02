package io.github.mojtaba98mz.bullion.ledger.messages;

import java.math.BigDecimal;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.account.Asset;

/** Command: settle a hedged buy — capture the order's hold and move the money and the metal. */
public record BookTrade(UUID orderId, String customerId, Asset metal, BigDecimal grams, BigDecimal amountEur) {
}
