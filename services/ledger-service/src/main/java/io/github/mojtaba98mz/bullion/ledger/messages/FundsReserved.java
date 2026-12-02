package io.github.mojtaba98mz.bullion.ledger.messages;

import java.util.UUID;

public record FundsReserved(UUID orderId, UUID holdId) implements ReserveFundsReply {
}
