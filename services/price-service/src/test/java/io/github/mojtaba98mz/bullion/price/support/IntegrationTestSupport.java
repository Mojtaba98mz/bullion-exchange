package io.github.mojtaba98mz.bullion.price.support;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import java.time.Instant;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real Redis (Testcontainers) and two fake upstream providers (WireMock) whose behaviour each test scripts.
 * Started once per JVM so the cached Spring context never points at a stopped server.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "pricefeed.ticks.enabled=false",
        "management.otlp.metrics.export.enabled=false",
        "pricefeed.resilience.sliding-window-size=4",
        "pricefeed.resilience.minimum-number-of-calls=4",
        "pricefeed.resilience.failure-rate-threshold=50",
        "pricefeed.resilience.wait-duration-in-open-state=60s",
        "pricefeed.resilience.retry-max-attempts=2",
        "pricefeed.resilience.retry-initial-backoff=10ms",
        "pricefeed.max-staleness=15m"
})
public abstract class IntegrationTestSupport {

    protected static final String XAU_PATH = "/v1/spot/XAU";

    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8.4")).withExposedPorts(6379);

    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    protected static final WireMockServer PRIMARY = new WireMockServer(wireMockConfig().dynamicPort());
    protected static final WireMockServer SECONDARY = new WireMockServer(wireMockConfig().dynamicPort());

    static {
        REDIS.start();
        KAFKA.start();
        PRIMARY.start();
        SECONDARY.start();
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("pricefeed.providers[0].name", () -> "primary");
        registry.add("pricefeed.providers[0].base-url", PRIMARY::baseUrl);
        registry.add("pricefeed.providers[0].read-timeout", () -> "300ms");
        registry.add("pricefeed.providers[1].name", () -> "secondary");
        registry.add("pricefeed.providers[1].base-url", SECONDARY::baseUrl);
        registry.add("pricefeed.providers[1].read-timeout", () -> "300ms");
    }

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected CircuitBreakerRegistry circuitBreakers;

    @BeforeEach
    void resetState() {
        PRIMARY.resetAll();
        SECONDARY.resetAll();
        redis.delete(redis.keys("price:*"));
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    protected static void healthy(WireMockServer provider, String price) {
        provider.stubFor(get(urlEqualTo(XAU_PATH)).willReturn(quote(price)));
    }

    protected static void down(WireMockServer provider) {
        provider.stubFor(get(urlEqualTo(XAU_PATH)).willReturn(aResponse().withStatus(503)));
    }

    protected static ResponseDefinitionBuilder quote(String price) {
        return aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"metal":"XAU","price":%s,"currency":"USD","timestamp":"%s"}
                        """.formatted(price, Instant.now()));
    }
}
