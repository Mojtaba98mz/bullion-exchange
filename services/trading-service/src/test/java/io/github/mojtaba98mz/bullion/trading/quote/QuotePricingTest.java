package io.github.mojtaba98mz.bullion.trading.quote;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class QuotePricingTest {

    private static final BigDecimal SPREAD = new BigDecimal("0.005");

    @Test
    void buyAddsTheSpreadAndRoundsHalfUp() {
        QuotePricing.Priced priced = QuotePricing.price(new BigDecimal("96.4500"), Side.BUY,
                new BigDecimal("10.0000"), SPREAD);

        assertThat(priced.pricePerGram()).isEqualTo(new BigDecimal("96.93"));
        assertThat(priced.total()).isEqualTo(new BigDecimal("969.30"));
    }

    @Test
    void sellSubtractsTheSpread() {
        QuotePricing.Priced priced = QuotePricing.price(new BigDecimal("96.4500"), Side.SELL,
                new BigDecimal("2.5000"), SPREAD);

        assertThat(priced.pricePerGram()).isEqualTo(new BigDecimal("95.97"));
        assertThat(priced.total()).isEqualTo(new BigDecimal("239.93"));
    }
}
