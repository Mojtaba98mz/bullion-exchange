package io.github.mojtaba98mz.bullion.ledger.messages;

/** The two possible answers to {@link ReserveFunds}. */
public sealed interface ReserveFundsReply permits FundsReserved, ReservationRejected {
}
