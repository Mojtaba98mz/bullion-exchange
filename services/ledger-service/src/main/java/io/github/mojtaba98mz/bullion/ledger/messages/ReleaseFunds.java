package io.github.mojtaba98mz.bullion.ledger.messages;

import java.util.UUID;

/** Command: give the order's held funds back to the customer (the trade will not happen). */
public record ReleaseFunds(UUID orderId, String customerId) {
}
