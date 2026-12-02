package io.github.mojtaba98mz.bullion.trading.messages;

import java.util.UUID;

/** Reply from ledger-service. Own copy of the contract; field names must match the other side. */
public record TradeBooked(UUID orderId, UUID transactionId) {
}
