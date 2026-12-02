package io.github.mojtaba98mz.bullion.trading.price;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The newest tick per metal, fed by {@code prices.ticks}. Quotes are priced from here, so pricing a quote never
 * calls another service.
 *
 * <p>Every instance needs every tick, so each one joins with its own random consumer group, starting from the
 * latest offset: old ticks are worthless.
 *
 * <p>The last tick to arrive wins: all ticks for one metal share a partition, so arrival order is publish order.
 * Ticks stamped in the future (beyond {@code trading.max-clock-skew}) are discarded — the timestamp comes from an
 * outside provider, and one bad clock must not freeze the price or switch off the staleness check.
 */
@Component
public class PriceCache {

    private static final Logger log = LoggerFactory.getLogger(PriceCache.class);

    private final Map<Metal, PriceTick> latest = new ConcurrentHashMap<>();
    private final JsonMapper json;
    private final Clock clock;
    private final TradingProperties properties;

    public PriceCache(JsonMapper json, Clock clock, TradingProperties properties) {
        this.json = json;
        this.clock = clock;
        this.properties = properties;
    }

    @KafkaListener(topics = "${trading.topics.prices}", groupId = "trading-prices-${random.uuid}",
            properties = "auto.offset.reset=latest")
    void onTick(ConsumerRecord<String, String> record) {
        PriceTick tick = json.readValue(record.value(), PriceTick.class);
        Instant latestAcceptable = clock.instant().plus(properties.maxClockSkew());
        if (tick.observedAt().isAfter(latestAcceptable)) {
            log.warn("Discarding {} tick from {} stamped {} — in the future", tick.metal(), tick.source(),
                    tick.observedAt());
            return;
        }
        latest.put(tick.metal(), tick);
    }

    public Optional<PriceTick> latest(Metal metal) {
        return Optional.ofNullable(latest.get(metal));
    }
}
