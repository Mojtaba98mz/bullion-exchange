package io.github.mojtaba98mz.bullion.ledger.account;

/** What an account holds: euros or a metal (ISO 4217 codes). */
public enum Asset {
    EUR,
    /** Gold, in grams */
    XAU,
    /** Silver, in grams */
    XAG
}
