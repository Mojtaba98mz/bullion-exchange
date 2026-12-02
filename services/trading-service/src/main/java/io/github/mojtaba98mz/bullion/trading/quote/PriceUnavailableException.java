package io.github.mojtaba98mz.bullion.trading.quote;

import io.github.mojtaba98mz.bullion.trading.price.Metal;

/** No recent enough price to quote from: better no quote than one on an old price. */
public class PriceUnavailableException extends RuntimeException {

    public PriceUnavailableException(Metal metal) {
        super("No current price for " + metal);
    }
}
