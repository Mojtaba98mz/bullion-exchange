package io.github.mojtaba98mz.bullion.trading.recovery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.hedge.HedgeOutcome;
import io.github.mojtaba98mz.bullion.trading.hedge.HedgeRequest;
import io.github.mojtaba98mz.bullion.trading.hedge.LiquidityProviderClient;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.support.IntegrationTestSupport;
import io.github.mojtaba98mz.bullion.trading.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * "Not found" is final only if the LP was asked after the validity: a hedge still in flight could otherwise fill at
 * the LP after the customer was released. Here the lookup answers "not found" while the validity still holds, but
 * returns only once the clock has moved well past it.
 */
@TestPropertySource(properties = "trading.recovery.interval-ms=100")
@Import(ExpiryBoundaryIntegrationTest.SlowLookup.class)
class ExpiryBoundaryIntegrationTest extends IntegrationTestSupport {

    @TestConfiguration
    static class SlowLookup {

        @Bean
        @Primary
        ClockMovingLookup clockMovingLookup(RestClient.Builder builder, TradingProperties properties, JsonMapper json,
                                            MutableClock clock) {
            return new ClockMovingLookup(builder, properties, json, clock);
        }
    }

    static class ClockMovingLookup extends LiquidityProviderClient {

        final AtomicBoolean armed = new AtomicBoolean();
        private final MutableClock clock;

        ClockMovingLookup(RestClient.Builder builder, TradingProperties properties, JsonMapper json,
                          MutableClock clock) {
            super(builder, properties, json);
            this.clock = clock;
        }

        @Override
        public HedgeOutcome lookup(HedgeRequest expected) {
            if (armed.getAndSet(false)) {
                clock.advance(Duration.ofSeconds(40));
            }
            return new HedgeOutcome.NotFound();
        }
    }

    @Autowired
    ClockMovingLookup lookup;

    @Test
    void lookupThatRanBeforeTheValidityNeverCountsAsExpired() {
        LIQUIDITY_PROVIDER.stubFor(post(urlEqualTo("/v1/orders")).willReturn(aResponse().withStatus(500)));
        tick(Metal.XAU, "96.4500");
        JsonNode placed = placeOrder("alice", quote("alice", Metal.XAU, "10"), "key-" + UUID.randomUUID()).getBody();
        UUID order = UUID.fromString(placed.path("orderId").asString());
        assertThat(messages("ledger.commands", order, 1, Duration.ofSeconds(15))).hasSize(1);
        ledgerReplies(UUID.randomUUID(), "alice", "FundsReserved", Map.of("orderId", order, "holdId", UUID.randomUUID()));
        await().atMost(Duration.ofSeconds(15)).until(() -> orderStatus("alice", order).equals("HEDGE_UNKNOWN"));

        lookup.armed.set(true);
        clock.advance(Duration.ofSeconds(6));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                LIQUIDITY_PROVIDER.verify(2, postRequestedFor(urlEqualTo("/v1/orders"))));
        assertThat(messages("ledger.commands", order, Integer.MAX_VALUE, Duration.ofSeconds(3)))
                .extracting(Message::type).containsExactly("ReserveFunds");
        assertThat(orderStatus("alice", order)).isEqualTo("HEDGE_UNKNOWN");
    }
}
