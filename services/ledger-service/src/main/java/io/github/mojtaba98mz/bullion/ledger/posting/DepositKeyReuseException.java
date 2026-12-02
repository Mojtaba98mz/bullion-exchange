package io.github.mojtaba98mz.bullion.ledger.posting;

/** The customer sent the same Idempotency-Key for a different deposit: a client bug, surfaced instead of hidden. */
public class DepositKeyReuseException extends RuntimeException {

    public DepositKeyReuseException(String key) {
        super("Idempotency-Key " + key + " was already used for a different deposit");
    }
}
