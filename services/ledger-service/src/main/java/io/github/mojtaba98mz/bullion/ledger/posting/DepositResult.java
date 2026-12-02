package io.github.mojtaba98mz.bullion.ledger.posting;

import java.util.UUID;

/** @param created {@code false} when the deposit had already been booked under the same reference */
public record DepositResult(UUID transactionId, boolean created) {
}
