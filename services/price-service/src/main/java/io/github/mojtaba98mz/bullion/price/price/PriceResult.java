package io.github.mojtaba98mz.bullion.price.price;

/**
 * @param stale {@code true} when every provider failed and the last known price was served instead
 */
public record PriceResult(SpotPrice spotPrice, boolean stale) {

    static PriceResult fresh(SpotPrice quote) {
        return new PriceResult(quote, false);
    }

    static PriceResult stale(SpotPrice quote) {
        return new PriceResult(quote, true);
    }
}
