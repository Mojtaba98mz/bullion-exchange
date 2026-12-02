package io.github.mojtaba98mz.bullion.trading.order;

/** The same Idempotency-Key was sent for a different order: a client bug, surfaced instead of hidden. */
public class IdempotencyKeyReuseException extends RuntimeException {

    public IdempotencyKeyReuseException(String key) {
        super("Idempotency-Key " + key + " was already used for a different order");
    }
}
