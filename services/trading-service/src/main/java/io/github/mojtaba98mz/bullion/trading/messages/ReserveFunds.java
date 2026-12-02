package io.github.mojtaba98mz.bullion.trading.messages;

import java.math.BigDecimal;
import java.util.UUID;

/** Command to ledger-service: set {@code amount} of {@code asset} aside: EUR for a buy, the metal (grams) for a sell. Own copy of the contract; field names must match the other side. */
public record ReserveFunds(UUID orderId, String customerId, String asset, BigDecimal amount) {
}
