package io.github.mojtaba98mz.bullion.ledger.api;

import java.math.BigDecimal;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record DepositRequest(@NotNull @Positive @Digits(integer = 16, fraction = 2) BigDecimal amountEur) {
}
