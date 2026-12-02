package io.github.mojtaba98mz.bullion.trading.support;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.price.PriceCache;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL and Kafka, WireMock as the liquidity provider, and a clock tests can move. Prices reach the
 * service the real way: as ticks on {@code prices.ticks}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.otlp.metrics.export.enabled=false")
@Import(IntegrationTestSupport.ClockOverride.class)
public abstract class IntegrationTestSupport {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");
    protected static final WireMockServer LIQUIDITY_PROVIDER = new WireMockServer(wireMockConfig().dynamicPort().globalTemplating(true));

    static {
        Startables.deepStart(POSTGRES, KAFKA).join();
        LIQUIDITY_PROVIDER.start();
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("trading.liquidity-provider.base-url", LIQUIDITY_PROVIDER::baseUrl);
    }

    @TestConfiguration
    static class ClockOverride {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @Autowired
    protected MutableClock clock;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected KafkaTemplate<String, String> kafka;

    @Autowired
    protected JsonMapper json;

    @Autowired
    protected PriceCache prices;

    @LocalServerPort
    int port;

    @BeforeEach
    void resetState() {
        clock.reset();
        LIQUIDITY_PROVIDER.resetAll();
        jdbc.sql("TRUNCATE orders, quotes, outbox_messages, inbox_messages").update();
    }

    protected RestClient api() {
        return RestClient.create("http://localhost:" + port);
    }

    /**
     * Publishes a tick observed now (by the test clock) and waits until the service has it. Repeats the send,
     * because the price listener only reads ticks published after it joined the topic.
     */
    protected void tick(Metal metal, String pricePerGram) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(300)).until(() -> {
            publishTick(metal, pricePerGram, clock.instant());
            return prices.latest(metal)
                    .filter(t -> t.pricePerGram().compareTo(new BigDecimal(pricePerGram)) == 0
                            && t.observedAt().equals(clock.instant()))
                    .isPresent();
        });
    }

    /** Publishes one tick without waiting for it to be accepted. */
    protected void publishTick(Metal metal, String pricePerGram, java.time.Instant observedAt) {
        Map<String, Object> tick = new LinkedHashMap<>();
        tick.put("metal", metal.name());
        tick.put("pricePerGram", new BigDecimal(pricePerGram));
        tick.put("currency", "EUR");
        tick.put("source", "test");
        tick.put("observedAt", observedAt.toString());
        ProducerRecord<String, String> record =
                new ProducerRecord<>("prices.ticks", metal.name(), json.writeValueAsString(tick));
        record.headers().add("message-id", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("message-type", "PriceTick".getBytes(StandardCharsets.UTF_8));
        kafka.send(record).join();
    }

    protected Clock clock() {
        return clock;
    }

    /** A record as another service sees it on the wire. */
    public record Message(String key, UUID id, String type, JsonNode payload) {
    }

    /** Records on {@code topic} whose payload is about {@code orderId}, until {@code count} arrived or timeout. */
    protected List<Message> messages(String topic, UUID orderId, int count, Duration timeout) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of(topic));
            List<Message> messages = new ArrayList<>();
            long deadline = System.nanoTime() + timeout.toNanos();
            while (messages.size() < count && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    JsonNode payload = json.readTree(record.value());
                    if (orderId.toString().equals(payload.path("orderId").asString())) {
                        messages.add(new Message(record.key(),
                                UUID.fromString(header(record, "message-id")), header(record, "message-type"),
                                payload));
                    }
                }
            }
            return messages;
        }
    }

    /** Publishes a reply the way ledger-service's outbox relay does. */
    protected void ledgerReplies(UUID messageId, String customerId, String type, Map<String, Object> payload) {
        ProducerRecord<String, String> record =
                new ProducerRecord<>("ledger.replies", customerId, json.writeValueAsString(payload));
        record.headers().add("message-id", messageId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("message-type", type.getBytes(StandardCharsets.UTF_8));
        kafka.send(record).join();
    }

    protected UUID quote(String customerId, Metal metal, String grams) {
        return quote(customerId, metal, "BUY", grams);
    }

    protected UUID quote(String customerId, Metal metal, String side, String grams) {
        JsonNode body = api().post().uri("/api/v1/customers/{c}/quotes", customerId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("metal", metal.name(), "side", side, "grams", new BigDecimal(grams)))
                .retrieve()
                .body(JsonNode.class);
        return UUID.fromString(body.path("quoteId").asString());
    }

    protected ResponseEntity<JsonNode> placeOrder(String customerId, UUID quoteId, String idempotencyKey) {
        return api().post().uri("/api/v1/customers/{c}/orders", customerId)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("quoteId", quoteId))
                .retrieve()
                .toEntity(JsonNode.class);
    }

    protected String orderStatus(String customerId, UUID orderId) {
        return api().get().uri("/api/v1/customers/{c}/orders/{o}", customerId, orderId)
                .retrieve().body(JsonNode.class).path("status").asString();
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }
}
