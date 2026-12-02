package io.github.mojtaba98mz.bullion.trading.order;

/**
 * The order state machine (design m2 §4). {@code HEDGING} is saved before the LP is called, so after a crash
 * {@code FUNDS_RESERVED} means "never asked the LP", and {@code HEDGING}/{@code HEDGE_UNKNOWN} mean "may have
 * asked — find out before anything else". A timeout is never treated as a failure.
 */
public enum OrderStatus {
    ACCEPTED,
    FUNDS_RESERVED,
    HEDGING,
    HEDGE_UNKNOWN,
    HEDGED,
    FILLED,
    RELEASING,
    REJECTED;

    public boolean isFinal() {
        return this == FILLED || this == REJECTED;
    }
}
