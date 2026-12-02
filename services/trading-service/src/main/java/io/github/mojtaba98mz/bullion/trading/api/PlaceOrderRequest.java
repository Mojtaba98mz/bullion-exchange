package io.github.mojtaba98mz.bullion.trading.api;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

public record PlaceOrderRequest(@NotNull UUID quoteId) {
}
