package io.github.mojtaba98mz.bullion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * A database blip must not cost a message (retry until it works); a message that can never work must not block
 * the partition (dead-letter topic, then move on).
 */
@SpringBootTest
@Import(ListenerErrorHandlingIntegrationTest.Listeners.class)
class ListenerErrorHandlingIntegrationTest extends ContainersSupport {

    /**
     * Registered once, by {@code @Import}. Listeners read from the earliest offset: a record sent before the
     * partition is assigned must still arrive.
     */
    @TestConfiguration
    static class Listeners {

        final ConcurrentHashMap<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
        final List<String> processed = new java.util.concurrent.CopyOnWriteArrayList<>();

        /** Fails as if its database were briefly down: four times per record, then succeeds. */
        @KafkaListener(topics = "t-flaky", groupId = "t-flaky", properties = "auto.offset.reset=earliest")
        void flaky(ConsumerRecord<String, String> record) {
            if (attempts.computeIfAbsent(record.value(), v -> new AtomicInteger()).incrementAndGet() <= 4) {
                throw new TransientDataAccessResourceException("database unavailable");
            }
            processed.add(record.value());
        }

        /** A bug or a bad message: fails the same way every time. */
        @KafkaListener(topics = "t-poison", groupId = "t-poison", properties = "auto.offset.reset=earliest")
        void poison(ConsumerRecord<String, String> record) {
            if (record.value().startsWith("bad")) {
                throw new IllegalStateException("cannot handle " + record.value());
            }
            processed.add(record.value());
        }
    }

    @Autowired
    Listeners listeners;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Test
    void transientFailuresAreRetriedUntilTheyPass() {
        kafka.send("t-flaky", "k", "blip-1").join();

        await().atMost(Duration.ofSeconds(30)).until(() -> listeners.processed.contains("blip-1"));
        assertThat(listeners.attempts.get("blip-1").get()).isEqualTo(5);
    }

    @Test
    void permanentFailureGoesToTheDeadLetterTopicAndTheNextRecordIsProcessed() {
        kafka.send("t-poison", "k", "bad-1").join();
        kafka.send("t-poison", "k", "good-1").join();

        await().atMost(Duration.ofSeconds(15)).until(() -> listeners.processed.contains("good-1"));
        List<ConsumerRecord<String, String>> dead = read("t-poison.DLT", 1, Duration.ofSeconds(15));
        assertThat(dead).extracting(ConsumerRecord::value).containsExactly("bad-1");
    }
}
