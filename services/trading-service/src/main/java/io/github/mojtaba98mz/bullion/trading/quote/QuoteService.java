package io.github.mojtaba98mz.bullion.trading.quote;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.price.PriceCache;
import io.github.mojtaba98mz.bullion.trading.price.PriceTick;
import org.springframework.stereotype.Service;

@Service
public class QuoteService {

    private final PriceCache prices;
    private final QuoteRepository quotes;
    private final TradingProperties properties;
    private final Clock clock;

    public QuoteService(PriceCache prices, QuoteRepository quotes, TradingProperties properties, Clock clock) {
        this.prices = prices;
        this.quotes = quotes;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Prices a quote from the newest tick, valid for {@code trading.quote-validity}.
     *
     * @throws PriceUnavailableException    if there is no tick younger than {@code trading.max-price-age}
     * @throws InvalidQuoteRequestException for a SELL (not supported until milestone 2), too many grams, or so few
     *                                      that the total rounds to zero
     */
    public Quote create(String customerId, Metal metal, Side side, BigDecimal grams) {
        if (side == Side.SELL) {
            throw new InvalidQuoteRequestException("SELL is not supported yet");
        }
        if (grams.compareTo(properties.maxGrams()) > 0) {
            throw new InvalidQuoteRequestException("At most " + properties.maxGrams() + " g per quote");
        }
        Instant now = clock.instant();
        PriceTick tick = prices.latest(metal)
                .filter(t -> Duration.between(t.observedAt(), now).compareTo(properties.maxPriceAge()) <= 0)
                .orElseThrow(() -> new PriceUnavailableException(metal));

        BigDecimal quantity = grams.setScale(4, RoundingMode.UNNECESSARY);
        QuotePricing.Priced priced = QuotePricing.price(tick.pricePerGram(), side, quantity, properties.spread());
        if (priced.total().signum() <= 0) {
            throw new InvalidQuoteRequestException("The total for " + quantity + " g rounds to EUR 0.00");
        }
        Quote quote = new Quote(UUID.randomUUID(), customerId, metal, side, quantity, priced.pricePerGram(),
                priced.total(), now.plus(properties.quoteValidity()));
        quotes.insert(quote, now);
        return quote;
    }
}
