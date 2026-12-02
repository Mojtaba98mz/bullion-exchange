package io.github.mojtaba98mz.bullion.ledger.api;

import java.math.BigDecimal;
import java.math.RoundingMode;

import io.github.mojtaba98mz.bullion.ledger.account.Asset;
import io.github.mojtaba98mz.bullion.ledger.account.Balance;

/** Money with 2 decimals, metals in grams with 4. */
public record BalanceResponse(Asset asset, BigDecimal balance, BigDecimal available) {

    static BalanceResponse from(Balance balance) {
        int scale = balance.asset() == Asset.EUR ? 2 : 4;
        return new BalanceResponse(balance.asset(), balance.balance().setScale(scale, RoundingMode.HALF_UP),
                balance.available().setScale(scale, RoundingMode.HALF_UP));
    }
}
