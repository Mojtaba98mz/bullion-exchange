package io.github.mojtaba98mz.bullion.price.price;

import java.time.Clock;
import java.time.Duration;

import io.github.mojtaba98mz.bullion.price.config.PriceFeedProperties;
import io.github.mojtaba98mz.bullion.price.provider.ProviderChain;
import io.github.mojtaba98mz.bullion.price.provider.ResilientProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Resolves a price by walking the provider chain in priority order.
 *
 * <ol>
 *   <li>Each provider is wrapped in its own retry and circuit breaker, so one slow or broken upstream
 *       costs a bounded amount of time and is skipped outright once its breaker opens.</li>
 *   <li>The first successful quote wins and becomes the new last-known price.</li>
 *   <li>If every provider fails, the last-known price is served <em>marked as stale</em>, as long as it is
 *       younger than {@code pricefeed.max-staleness}. Older than that, the honest answer is 503.</li>
 * </ol>
 */
@Service
public class PriceService {

    private static final Logger log = LoggerFactory.getLogger(PriceService.class);

    private final ProviderChain providers;
    private final LastKnownPriceCache lastKnown;
    private final Duration maxStaleness;
    private final Clock clock;

    public PriceService(ProviderChain providers, LastKnownPriceCache lastKnown, PriceFeedProperties properties,
                        Clock clock) {
        this.providers = providers;
        this.lastKnown = lastKnown;
        this.maxStaleness = properties.maxStaleness();
        this.clock = clock;
    }

    public PriceResult latest(Metal metal) {
        for (ResilientProvider provider : providers.providers()) {
            try {
                SpotPrice quote = provider.fetch(metal);
                lastKnown.store(quote);
                return PriceResult.fresh(quote);
            } catch (RuntimeException e) {
                log.warn("Provider {} failed for {}: {}", provider.name(), metal, e.toString());
            }
        }
        return lastKnown.load(metal)
                .filter(this::recentEnough)
                .map(PriceResult::stale)
                .orElseThrow(() -> new PriceUnavailableException(metal));
    }

    private boolean recentEnough(SpotPrice quote) {
        return Duration.between(quote.observedAt(), clock.instant()).compareTo(maxStaleness) <= 0;
    }
}
