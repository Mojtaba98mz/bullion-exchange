package io.github.mojtaba98mz.bullion.trading.order;

public enum RejectReason {
    /** The ledger refused the reservation. */
    INSUFFICIENT_FUNDS,
    /** The LP definitively refused the hedge. */
    HEDGE_REJECTED,
    /** The hedge's validity passed before the LP filled it. */
    HEDGE_EXPIRED
}
