package io.github.mojtaba98mz.bullion.ledger.messages;

import java.math.BigDecimal;
import java.util.UUID;

/** Command: set {@code amount} EUR of the customer's available balance aside for {@code orderId}. */
public record ReserveFunds(UUID orderId, String customerId, BigDecimal amount) {
}
