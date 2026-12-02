package io.github.mojtaba98mz.bullion.trading.price;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The newest tick per metal, fed by {@code prices.ticks}. Quotes are priced from here, so pricing a quote never
 * calls another service.
 *
 * <p>Every instance needs every tick, so each one joins with its own random consumer group, starting from the
 * latest offset: old ticks are worthless.
 */
@Component
public class PriceCache {

    private final Map<Metal, PriceTick> latest = new ConcurrentHashMap<>();
    private final JsonMapper json;

    public PriceCache(JsonMapper json) {
        this.json = json;
    }

    @KafkaListener(topics = "${trading.topics.prices}", groupId = "trading-prices-${random.uuid}",
            properties = "auto.offset.reset=latest")
    void onTick(ConsumerRecord<String, String> record) {
        PriceTick tick = json.readValue(record.value(), PriceTick.class);
        latest.merge(tick.metal(), tick, (current, next) ->
                next.observedAt().isBefore(current.observedAt()) ? current : next);
    }

    public Optional<PriceTick> latest(Metal metal) {
        return Optional.ofNullable(latest.get(metal));
    }
}
