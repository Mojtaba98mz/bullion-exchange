package io.github.mojtaba98mz.bullion.ledger.hold;

/**
 * {@code REJECTED} records a reservation that was refused: it moves no balance, but it makes the refusal the
 * order's permanent answer, so a re-sent reservation cannot succeed later.
 */
public enum HoldStatus {
    HELD,
    CAPTURED,
    RELEASED,
    REJECTED
}
