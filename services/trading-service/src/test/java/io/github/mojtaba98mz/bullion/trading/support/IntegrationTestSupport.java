package io.github.mojtaba98mz.bullion.trading.support;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.price.PriceCache;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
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
    protected static final WireMockServer LIQUIDITY_PROVIDER = new WireMockServer(wireMockConfig().dynamicPort());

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
        Map<String, Object> tick = new LinkedHashMap<>();
        tick.put("metal", metal.name());
        tick.put("pricePerGram", new BigDecimal(pricePerGram));
        tick.put("currency", "EUR");
        tick.put("source", "test");
        tick.put("observedAt", clock.instant().toString());
        String payload = json.writeValueAsString(tick);
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(300)).until(() -> {
            ProducerRecord<String, String> record = new ProducerRecord<>("prices.ticks", metal.name(), payload);
            record.headers().add("message-id", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
            record.headers().add("message-type", "PriceTick".getBytes(StandardCharsets.UTF_8));
            kafka.send(record).join();
            return prices.latest(metal)
                    .filter(t -> t.pricePerGram().compareTo(new BigDecimal(pricePerGram)) == 0
                            && t.observedAt().equals(clock.instant()))
                    .isPresent();
        });
    }

    protected Clock clock() {
        return clock;
    }
}
