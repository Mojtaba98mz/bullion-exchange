package io.github.mojtaba98mz.bullion.price.price;

import java.time.Duration;
import java.util.Optional;

import io.github.mojtaba98mz.bullion.price.config.PriceFeedProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Last successfully fetched quote per metal, shared by every instance of the service.
 * This is what lets the service degrade to "slightly old" instead of "down" when all providers fail.
 */
@Component
public class LastKnownPriceCache {

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final Duration retention;

    public LastKnownPriceCache(StringRedisTemplate redis, JsonMapper json, PriceFeedProperties properties) {
        this.redis = redis;
        this.json = json;
        this.retention = properties.cacheRetention();
    }

    public void store(SpotPrice quote) {
        redis.opsForValue().set(key(quote.metal()), json.writeValueAsString(quote), retention);
    }

    public Optional<SpotPrice> load(Metal metal) {
        String stored = redis.opsForValue().get(key(metal));
        if (stored == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.readValue(stored, SpotPrice.class));
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    static String key(Metal metal) {
        return "price:last:" + metal;
    }
}
