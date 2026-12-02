package io.github.mojtaba98mz.bullion.trading.quote;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** The house quotes the mid price plus its spread when the customer buys, minus it when the customer sells. */
public final class QuotePricing {

    public record Priced(BigDecimal pricePerGram, BigDecimal total) {
    }

    private QuotePricing() {
    }

    public static Priced price(BigDecimal midPerGram, Side side, BigDecimal grams, BigDecimal spread) {
        BigDecimal factor = side == Side.BUY ? BigDecimal.ONE.add(spread) : BigDecimal.ONE.subtract(spread);
        BigDecimal pricePerGram = midPerGram.multiply(factor).setScale(2, RoundingMode.HALF_UP);
        return new Priced(pricePerGram, pricePerGram.multiply(grams).setScale(2, RoundingMode.HALF_UP));
    }
}
