package io.github.mojtaba98mz.bullion.ledger.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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
 * Real PostgreSQL and Kafka. After every test the three ledger invariants are asserted, whatever the test did.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.otlp.metrics.export.enabled=false")
public abstract class IntegrationTestSupport {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    static {
        Startables.deepStart(POSTGRES, KAFKA).join();
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    public record Reply(String type, JsonNode payload) {
    }

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected KafkaTemplate<String, String> kafka;

    @Autowired
    protected JsonMapper json;

    @LocalServerPort
    int port;

    @BeforeEach
    void resetLedger() {
        jdbc.sql("TRUNCATE postings, holds, ledger_transactions, outbox_messages, inbox_messages").update();
        jdbc.sql("DELETE FROM accounts WHERE type = 'CUSTOMER'").update();
        jdbc.sql("UPDATE accounts SET balance = 0, available = 0").update();
    }

    @AfterEach
    void ledgerInvariantsHold() {
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM (SELECT asset FROM postings GROUP BY asset HAVING sum(amount) <> 0) u
                        """).query(Integer.class).single())
                .as("every asset's postings sum to zero").isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM accounts a
                          LEFT JOIN (SELECT account_id, sum(amount) AS total FROM postings GROUP BY account_id) p
                            ON p.account_id = a.id
                         WHERE a.balance <> coalesce(p.total, 0)
                        """).query(Integer.class).single())
                .as("every balance equals the sum of its postings").isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM accounts a
                          LEFT JOIN (SELECT account_id, sum(amount) AS held FROM holds WHERE status = 'HELD'
                                      GROUP BY account_id) h ON h.account_id = a.id
                         WHERE a.type = 'CUSTOMER' AND a.available <> a.balance - coalesce(h.held, 0)
                        """).query(Integer.class).single())
                .as("every customer's available balance equals balance minus held funds").isZero();
    }

    protected RestClient api() {
        return RestClient.create("http://localhost:" + port);
    }

    /** Sends a command the way trading-service's outbox relay does. */
    protected void sendCommand(UUID messageId, String customerId, String type, String payload) {
        ProducerRecord<String, String> record = new ProducerRecord<>("ledger.commands", customerId, payload);
        record.headers().add("message-id", messageId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("message-type", type.getBytes(StandardCharsets.UTF_8));
        kafka.send(record).join();
    }

    protected UUID sendCommand(String customerId, String type, Object payload) {
        UUID id = UUID.randomUUID();
        sendCommand(id, customerId, type, json.writeValueAsString(payload));
        return id;
    }

    /** Replies on ledger.replies about {@code orderId}, waiting until {@code count} arrived or {@code timeout}. */
    protected List<Reply> replies(UUID orderId, int count, Duration timeout) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of("ledger.replies"));
            List<Reply> replies = new ArrayList<>();
            long deadline = System.nanoTime() + timeout.toNanos();
            while (replies.size() < count && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    JsonNode payload = json.readTree(record.value());
                    if (orderId.toString().equals(payload.path("orderId").asString())) {
                        replies.add(new Reply(new String(record.headers().lastHeader("message-type").value(),
                                StandardCharsets.UTF_8), payload));
                    }
                }
            }
            return replies;
        }
    }

    protected Reply reply(UUID orderId) {
        List<Reply> replies = replies(orderId, 1, Duration.ofSeconds(15));
        assertThat(replies).as("reply for order " + orderId).hasSize(1);
        return replies.getFirst();
    }

    protected Map<String, BigDecimal[]> balances(String owner) {
        Map<String, BigDecimal[]> result = new java.util.HashMap<>();
        jdbc.sql("SELECT asset, balance, available FROM accounts WHERE owner_id = :owner")
                .param("owner", owner)
                .query((rs, n) -> result.put(rs.getString("asset"),
                        new BigDecimal[]{rs.getBigDecimal("balance"), rs.getBigDecimal("available")}))
                .list();
        return result;
    }

    /** Records on ledger.commands.DLT about the order. */
    protected int deadLetters(UUID order, Duration timeout) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of("ledger.commands.DLT"));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + timeout.toNanos();
            while (found.isEmpty() && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(200)).forEach(r -> {
                    if (r.value().contains(order.toString())) {
                        found.add(r);
                    }
                });
            }
            return found.size();
        }
    }
}
