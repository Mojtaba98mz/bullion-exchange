package io.github.mojtaba98mz.bullion.trading.order;

import java.util.UUID;

/** Each quote can be ordered once. */
public class QuoteAlreadyOrderedException extends RuntimeException {

    public QuoteAlreadyOrderedException(UUID quoteId) {
        super("Quote " + quoteId + " has already been ordered");
    }
}
