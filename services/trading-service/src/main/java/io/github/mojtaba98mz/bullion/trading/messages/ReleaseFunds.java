package io.github.mojtaba98mz.bullion.trading.messages;

import java.util.UUID;

/** Command to ledger-service: give the order's held funds back. Own copy of the contract; field names must match the other side. */
public record ReleaseFunds(UUID orderId, String customerId) {
}
