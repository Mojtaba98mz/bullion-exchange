package io.github.mojtaba98mz.bullion.trading.api;

import java.math.BigDecimal;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** @param grams positive, at most 4 decimals */
public record CreateQuoteRequest(@NotNull Metal metal,
                                 @NotNull Side side,
                                 @NotNull @Positive @Digits(integer = 14, fraction = 4) BigDecimal grams) {
}
