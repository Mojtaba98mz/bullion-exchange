package io.github.mojtaba98mz.bullion.price.provider;

import io.github.mojtaba98mz.bullion.price.price.Metal;
import io.github.mojtaba98mz.bullion.price.price.SpotPrice;

/** One upstream source of spot prices. Implementations do no retrying or fallback of their own. */
public interface PriceProvider {

    String name();

    SpotPrice fetch(Metal metal);
}
