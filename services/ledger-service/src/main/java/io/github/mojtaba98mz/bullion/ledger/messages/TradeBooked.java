package io.github.mojtaba98mz.bullion.ledger.messages;

import java.util.UUID;

public record TradeBooked(UUID orderId, UUID transactionId) {
}
