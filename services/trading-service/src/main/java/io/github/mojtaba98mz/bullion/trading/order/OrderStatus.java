package io.github.mojtaba98mz.bullion.trading.order;

/** Milestone 1 subset of the order state machine (design §5); milestone 2 adds the unknown-hedge and release paths. */
public enum OrderStatus {
    ACCEPTED,
    FUNDS_RESERVED,
    HEDGED,
    FILLED,
    REJECTED
}
