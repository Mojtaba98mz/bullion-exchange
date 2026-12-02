package io.github.mojtaba98mz.bullion.ledger.messages;

import java.util.UUID;

/** @param reason {@code INSUFFICIENT_FUNDS} */
public record ReservationRejected(UUID orderId, String reason) implements ReserveFundsReply {
}
