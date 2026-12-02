package io.github.mojtaba98mz.bullion.price.tick;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.mojtaba98mz.bullion.price.support.IntegrationTestSupport;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

class PriceTickPublisherIntegrationTest extends IntegrationTestSupport {

    record Tick(String metal, BigDecimal pricePerGram, String currency, String source, Instant observedAt) {
    }

    record ReceivedTick(String key, String messageType, Tick tick) {
    }

    @Autowired
    PriceTickPublisher publisher;

    @Autowired
    JsonMapper json;

    Instant testStart;

    @BeforeEach
    void markStart() {
        testStart = Instant.now();
    }

    @Test
    void publishesAPerGramTickForEachMetal() {
        spot(PRIMARY, "XAU", "3110.35");
        spot(PRIMARY, "XAG", "31.10");

        publisher.publishAll();

        List<ReceivedTick> ticks = ticksSinceTestStart(2, Duration.ofSeconds(15));
        assertThat(ticks).extracting(ReceivedTick::key).containsExactlyInAnyOrder("XAU", "XAG");
        assertThat(ticks).allSatisfy(t -> {
            assertThat(t.messageType()).isEqualTo("PriceTick");
            assertThat(t.tick().source()).isEqualTo("primary");
            assertThat(t.tick().currency()).isEqualTo("EUR");
            assertThat(t.tick().metal()).isEqualTo(t.key());
        });
        assertThat(tick(ticks, "XAU").pricePerGram()).isEqualTo(new BigDecimal("100.0001"));
        assertThat(tick(ticks, "XAG").pricePerGram()).isEqualTo(new BigDecimal("0.9999"));
    }

    @Test
    void publishesNoTickWhenOnlyAStalePriceIsAvailable() {
        spot(PRIMARY, "XAU", "3110.35");
        publisher.publishAll();
        assertThat(ticksSinceTestStart(1, Duration.ofSeconds(15))).hasSize(1);

        PRIMARY.stubFor(get(urlEqualTo(XAU_PATH)).willReturn(aResponse().withStatus(500)));
        SECONDARY.stubFor(get(urlEqualTo(XAU_PATH)).willReturn(aResponse().withStatus(500)));
        publisher.publishAll();

        assertThat(ticksSinceTestStart(Integer.MAX_VALUE, Duration.ofSeconds(2))).hasSize(1);
    }

    private static Tick tick(List<ReceivedTick> ticks, String metal) {
        return ticks.stream().filter(t -> t.key().equals(metal)).findFirst().orElseThrow().tick();
    }

    private static void spot(WireMockServer provider, String metal, String pricePerOunce) {
        provider.stubFor(get(urlEqualTo("/v1/spot/" + metal)).willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"metal":"%s","price":%s,"currency":"EUR","timestamp":"%s"}
                        """.formatted(metal, pricePerOunce, Instant.now()))));
    }

    /** Ticks observed after this test started; earlier tests' ticks are still on the topic. */
    private List<ReceivedTick> ticksSinceTestStart(int count, Duration timeout) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of("prices.ticks"));
            List<ReceivedTick> ticks = new ArrayList<>();
            long deadline = System.nanoTime() + timeout.toNanos();
            while (ticks.size() < count && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    Tick tick = json.readValue(record.value(), Tick.class);
                    if (!tick.observedAt().isBefore(testStart)) {
                        ticks.add(new ReceivedTick(record.key(), new String(
                                record.headers().lastHeader("message-type").value(), StandardCharsets.UTF_8), tick));
                    }
                }
            }
            return ticks;
        }
    }
}
