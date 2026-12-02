package io.github.mojtaba98mz.bullion.systemtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class BuyThenSellSystemTest extends SystemTestSupport {

    @Test
    void sellAfterBuyReturnsEurosForMetal() {
        String alice = customer("alice");
        PlatformClient.deposit(alice, "1000.00");
        BigDecimal pnlBefore = InvariantChecker.balance("HOUSE-PNL", "EUR");

        UUID buy = PlatformClient.buy(alice, "XAU", "2");
        JsonNode bought = PlatformClient.awaitFinal(alice, buy, Duration.ofSeconds(60));
        UUID sell = PlatformClient.sell(alice, "XAU", "1");
        JsonNode sold = PlatformClient.awaitFinal(alice, sell, Duration.ofSeconds(60));

        assertThat(bought.path("status").asString()).isEqualTo("FILLED");
        assertThat(sold.path("status").asString()).isEqualTo("FILLED");
        BigDecimal expectedEur = new BigDecimal("1000.00")
                .subtract(new BigDecimal(bought.path("total").asString()))
                .add(new BigDecimal(sold.path("total").asString()));
        assertThat(PlatformClient.balances(alice).get("XAU")).isEqualByComparingTo("1.0000");
        assertThat(PlatformClient.balances(alice).get("EUR")).isEqualByComparingTo(expectedEur);
        assertThat(InvariantChecker.balance("HOUSE-PNL", "EUR")).isGreaterThan(pnlBefore);
    }
}
