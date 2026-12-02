package io.github.mojtaba98mz.bullion.trading.messages;

import java.util.UUID;

/** Event: the order ended without a trade. Own copy of the contract; field names must match the other side. */
public record OrderRejected(UUID orderId, String customerId, String reason) {
}
