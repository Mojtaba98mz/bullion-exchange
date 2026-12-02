package io.github.mojtaba98mz.bullion.trading.order;

import java.util.UUID;

/** The quote's validity ran out before it was ordered. */
public class QuoteExpiredException extends RuntimeException {

    public QuoteExpiredException(UUID quoteId) {
        super("Quote " + quoteId + " has expired");
    }
}
