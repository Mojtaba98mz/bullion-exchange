package io.github.mojtaba98mz.bullion.trading.order;

import java.util.UUID;

/** No such quote for this customer. */
public class QuoteNotFoundException extends RuntimeException {

    public QuoteNotFoundException(UUID quoteId) {
        super("Quote " + quoteId + " not found");
    }
}
