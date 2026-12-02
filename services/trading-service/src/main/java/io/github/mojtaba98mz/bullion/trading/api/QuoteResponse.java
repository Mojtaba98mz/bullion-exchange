package io.github.mojtaba98mz.bullion.trading.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Quote;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

public record QuoteResponse(UUID quoteId, Metal metal, Side side, BigDecimal grams, BigDecimal pricePerGram,
                            BigDecimal total, String currency, Instant expiresAt) {

    static QuoteResponse from(Quote quote) {
        return new QuoteResponse(quote.id(), quote.metal(), quote.side(), quote.grams(), quote.pricePerGram(),
                quote.total(), "EUR", quote.expiresAt());
    }
}
