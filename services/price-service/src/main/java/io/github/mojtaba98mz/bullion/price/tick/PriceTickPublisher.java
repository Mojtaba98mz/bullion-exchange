package io.github.mojtaba98mz.bullion.price.tick;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.price.price.Metal;
import io.github.mojtaba98mz.bullion.price.price.PriceResult;
import io.github.mojtaba98mz.bullion.price.price.PriceService;
import io.github.mojtaba98mz.bullion.price.price.PriceUnavailableException;
import io.github.mojtaba98mz.bullion.price.price.SpotPrice;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes the current price of every metal, converted from troy ounces to grams.
 *
 * <p>Only <em>fresh</em> prices are published. When every provider is down, the API may still serve the last known
 * price marked stale, but nobody should trade on it: trading-service stops quoting once ticks stop arriving.
 *
 * <p>No outbox: this service has no database, and a lost tick is replaced by the next one a second later.
 */
@Component
public class PriceTickPublisher {

    static final BigDecimal GRAMS_PER_TROY_OUNCE = new BigDecimal("31.1034768");

    private static final Logger log = LoggerFactory.getLogger(PriceTickPublisher.class);

    private final PriceService prices;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final String topic;

    public PriceTickPublisher(PriceService prices, KafkaTemplate<String, String> kafka, JsonMapper json,
                              @Value("${pricefeed.ticks.topic:prices.ticks}") String topic) {
        this.prices = prices;
        this.kafka = kafka;
        this.json = json;
        this.topic = topic;
    }

    public void publishAll() {
        for (Metal metal : Metal.values()) {
            publish(metal);
        }
    }

    private void publish(Metal metal) {
        PriceResult result;
        try {
            result = prices.latest(metal);
        } catch (PriceUnavailableException e) {
            log.debug("No price for {}, no tick", metal);
            return;
        }
        if (result.stale()) {
            log.debug("Only a stale price for {}, no tick", metal);
            return;
        }
        SpotPrice spot = result.spotPrice();
        PriceTick tick = new PriceTick(metal,
                spot.pricePerOunce().divide(GRAMS_PER_TROY_OUNCE, 4, RoundingMode.HALF_UP),
                spot.currency(), spot.provider(), spot.observedAt());

        ProducerRecord<String, String> record = new ProducerRecord<>(topic, metal.name(), json.writeValueAsString(tick));
        record.headers().add("message-id", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("message-type", "PriceTick".getBytes(StandardCharsets.UTF_8));
        kafka.send(record).whenComplete((sent, error) -> {
            if (error != null) {
                log.warn("Could not publish {} tick: {}", metal, error.toString());
            }
        });
    }
}
