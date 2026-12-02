package io.github.mojtaba98mz.bullion.ledger.account;

import java.math.BigDecimal;

/**
 * @param balance   what the owner holds
 * @param available what the owner can still commit: balance minus funds held for in-flight orders
 */
public record Balance(Asset asset, BigDecimal balance, BigDecimal available) {
}
