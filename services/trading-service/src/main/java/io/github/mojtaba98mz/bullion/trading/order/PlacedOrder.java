package io.github.mojtaba98mz.bullion.trading.order;

/** @param created {@code false} when the Idempotency-Key had already placed this order */
public record PlacedOrder(Order order, boolean created) {
}
