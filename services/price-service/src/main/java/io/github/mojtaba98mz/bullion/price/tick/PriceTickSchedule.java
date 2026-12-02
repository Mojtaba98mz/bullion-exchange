package io.github.mojtaba98mz.bullion.price.tick;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Kept apart from the publisher so tests can switch the background schedule off and publish on demand. */
@Component
@ConditionalOnProperty(name = "pricefeed.ticks.enabled", matchIfMissing = true)
class PriceTickSchedule {

    private final PriceTickPublisher publisher;

    PriceTickSchedule(PriceTickPublisher publisher) {
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${pricefeed.tick-interval-ms:1000}")
    void tick() {
        publisher.publishAll();
    }
}
