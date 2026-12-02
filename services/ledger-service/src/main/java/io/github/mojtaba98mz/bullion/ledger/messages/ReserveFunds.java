package io.github.mojtaba98mz.bullion.ledger.messages;

import java.math.BigDecimal;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.account.Asset;

/**
 * Command: set {@code amount} of the customer's available {@code asset} aside for {@code orderId} — euros for a buy,
 * grams of metal for a sell.
 */
public record ReserveFunds(UUID orderId, String customerId, Asset asset, BigDecimal amount) {
}
