package io.github.mojtaba98mz.bullion.price.price;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import tools.jackson.databind.json.JsonMapper;
import io.github.mojtaba98mz.bullion.price.api.PriceResponse;
import io.github.mojtaba98mz.bullion.price.support.IntegrationTestSupport;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class PriceFeedIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JsonMapper objectMapper;

    @Test
    void servesThePrimaryProviderWhenItIsHealthy() {
        healthy(PRIMARY, "2650.40");
        healthy(SECONDARY, "2651.00");

        PriceResponse price = gold();

        assertThat(price.provider()).isEqualTo("primary");
        assertThat(price.pricePerOunce()).isEqualByComparingTo("2650.40");
        assertThat(price.stale()).isFalse();
        SECONDARY.verify(0, getRequestedFor(urlEqualTo(XAU_PATH)));
    }

    @Test
    void retriesATransientFailureOnTheSameProvider() {
        PRIMARY.stubFor(get(urlEqualTo(XAU_PATH)).inScenario("flaky")
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("recovered"));
        PRIMARY.stubFor(get(urlEqualTo(XAU_PATH)).inScenario("flaky")
                .whenScenarioStateIs("recovered")
                .willReturn(quote("2650.40")));
        healthy(SECONDARY, "2651.00");

        assertThat(gold().provider()).isEqualTo("primary");
        PRIMARY.verify(2, getRequestedFor(urlEqualTo(XAU_PATH)));
        SECONDARY.verify(0, getRequestedFor(urlEqualTo(XAU_PATH)));
    }

    @Test
    void fallsBackToTheSecondaryProviderWhenThePrimaryIsDown() {
        down(PRIMARY);
        healthy(SECONDARY, "2651.00");

        PriceResponse price = gold();

        assertThat(price.provider()).isEqualTo("secondary");
        assertThat(price.stale()).isFalse();
        PRIMARY.verify(2, getRequestedFor(urlEqualTo(XAU_PATH))); // one call + one retry, then give up
    }

    @Test
    void slowProviderIsCutOffByTheReadTimeout() {
        PRIMARY.stubFor(get(urlEqualTo(XAU_PATH)).willReturn(quote("2650.40").withFixedDelay(2_000)));
        healthy(SECONDARY, "2651.00");

        long started = System.nanoTime();
        PriceResponse price = gold();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        assertThat(price.provider()).isEqualTo("secondary");
        assertThat(elapsed).isLessThan(Duration.ofMillis(1_500)); // 2 attempts x 300 ms timeout, not 2 x 2 s
    }

    @Test
    void openCircuitStopsCallingABrokenProvider() {
        down(PRIMARY);
        healthy(SECONDARY, "2651.00");

        for (int i = 0; i < 6; i++) {
            assertThat(gold().provider()).isEqualTo("secondary");
        }

        // Requests 1 and 2 made two attempts each; the 4th failure opened the breaker.
        // Requests 3 to 6 never reached the primary at all.
        PRIMARY.verify(4, getRequestedFor(urlEqualTo(XAU_PATH)));
        assertThat(circuitBreakers.circuitBreaker("primary").getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void servesTheLastKnownPriceMarkedStaleWhenEveryProviderFails() {
        healthy(PRIMARY, "2650.40");
        assertThat(gold().stale()).isFalse();

        PRIMARY.resetAll();
        down(PRIMARY);
        down(SECONDARY);

        PriceResponse price = gold();
        assertThat(price.stale()).isTrue();
        assertThat(price.pricePerOunce()).isEqualByComparingTo("2650.40");
        assertThat(price.provider()).isEqualTo("primary");
    }

    @Test
    void refusesToServeAPriceOlderThanTheStalenessLimit() throws Exception {
        SpotPrice old = new SpotPrice(Metal.XAU, new BigDecimal("2600.00"), "USD", "primary",
                Instant.now().minus(Duration.ofHours(2)));
        redis.opsForValue().set(LastKnownPriceCache.key(Metal.XAU), objectMapper.writeValueAsString(old));
        down(PRIMARY);
        down(SECONDARY);

        ResponseEntity<String> response = rest.getForEntity("/api/v1/prices/XAU", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void answers503WhenNothingIsAvailable() {
        down(PRIMARY);
        down(SECONDARY);

        ResponseEntity<String> response = rest.getForEntity("/api/v1/prices/XAU", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    private PriceResponse gold() {
        ResponseEntity<PriceResponse> response = rest.getForEntity("/api/v1/prices/XAU", PriceResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }
}
