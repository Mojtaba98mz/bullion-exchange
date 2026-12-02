package io.github.mojtaba98mz.bullion.systemtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The LP rejects, answers too slowly, or cannot be reached; every order still ends exactly once. */
class LpFailureSystemTest extends SystemTestSupport {

    /** The faults overlay sets trading.hedge.validity to 10 s. */
    private static final Duration HEDGE_VALIDITY = Duration.ofSeconds(10);

    @Test
    void buyFlowSurvivesALiquidityProviderTimeout() {
        String bob = customer("bob");
        PlatformClient.deposit(bob, "1000.00");
        Faults.slowResponses(Duration.ofSeconds(5));

        UUID order = PlatformClient.buy(bob, "XAU", "1");
        PlatformClient.awaitStatus(bob, order, "HEDGE_UNKNOWN", Duration.ofSeconds(30));
        Faults.clear();
        JsonNode result = PlatformClient.awaitFinal(bob, order, Duration.ofSeconds(60));

        assertThat(result.path("status").asString()).isEqualTo("FILLED");
        assertThat(result.path("rejectReason").isNull()).isTrue();
        assertThat(LpAdmin.order(order)).hasValueSatisfying(lp ->
                assertThat(lp.path("status").asString()).isEqualTo("FILLED"));
        assertThat(PlatformClient.balances(bob).get("XAU")).isEqualByComparingTo("1.0000");
    }

    @Test
    void rejectedHedgeReleasesTheCustomersFunds() {
        String carol = customer("carol");
        PlatformClient.deposit(carol, "500.00");
        LpAdmin.rejectNext(1);

        UUID order = PlatformClient.buy(carol, "XAU", "1");
        JsonNode result = PlatformClient.awaitFinal(carol, order, Duration.ofSeconds(60));

        assertThat(result.path("status").asString()).isEqualTo("REJECTED");
        assertThat(result.path("rejectReason").asString()).isEqualTo("HEDGE_REJECTED");
        Map<String, java.math.BigDecimal> balances = PlatformClient.balances(carol);
        assertThat(balances.get("EUR")).isEqualByComparingTo("500.00");
        assertThat(PlatformClient.available(carol).get("EUR")).isEqualByComparingTo("500.00");
        assertThat(balances.get("XAU")).isEqualByComparingTo("0");
    }

    @Test
    void hedgeThatNeverArrivedIsSentAgainWhileValid() {
        String dave = customer("dave");
        PlatformClient.deposit(dave, "1000.00");
        Faults.cutLp();

        UUID order = PlatformClient.buy(dave, "XAU", "1");
        PlatformClient.awaitStatus(dave, order, "HEDGE_UNKNOWN", Duration.ofSeconds(30));
        assertThat(LpAdmin.order(order)).isEmpty();
        Faults.restoreLp();
        JsonNode result = PlatformClient.awaitFinal(dave, order, Duration.ofSeconds(60));

        assertThat(result.path("status").asString()).isEqualTo("FILLED");
        assertThat(LpAdmin.order(order)).hasValueSatisfying(lp ->
                assertThat(lp.path("status").asString()).isEqualTo("FILLED"));
    }

    @Test
    void hedgeUnreachablePastItsValidityIsReleased() {
        String erin = customer("erin");
        PlatformClient.deposit(erin, "1000.00");
        Faults.cutLp();

        UUID order = PlatformClient.buy(erin, "XAU", "1");
        Instant placed = Instant.now();
        PlatformClient.awaitStatus(erin, order, "HEDGE_UNKNOWN", Duration.ofSeconds(30));
        Instant pastValidity = placed.plus(HEDGE_VALIDITY).plusSeconds(5);
        await().atMost(Duration.ofSeconds(30)).until(() -> Instant.now().isAfter(pastValidity));
        assertThat(PlatformClient.status(erin, order)).isEqualTo("HEDGE_UNKNOWN");
        Faults.restoreLp();
        JsonNode result = PlatformClient.awaitFinal(erin, order, Duration.ofSeconds(90));

        assertThat(result.path("status").asString()).isEqualTo("REJECTED");
        assertThat(result.path("rejectReason").asString()).isEqualTo("HEDGE_EXPIRED");
        Optional<JsonNode> atLp = LpAdmin.order(order);
        assertThat(atLp.map(lp -> lp.path("status").asString()).orElse("NOT_FOUND")).isIn("NOT_FOUND", "REJECTED");
        assertThat(PlatformClient.available(erin).get("EUR")).isEqualByComparingTo("1000.00");
        assertThat(PlatformClient.balances(erin).get("XAU")).isEqualByComparingTo("0");
    }
}
