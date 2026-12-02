package io.github.mojtaba98mz.bullion.trading.messages;

import java.math.BigDecimal;
import java.util.UUID;

/** Command to ledger-service: set the order's total aside from the customer's available euros. Own copy of the contract; field names must match the other side. */
public record ReserveFunds(UUID orderId, String customerId, BigDecimal amount) {
}
