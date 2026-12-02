package io.github.mojtaba98mz.bullion.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.posting.LedgerService;
import io.github.mojtaba98mz.bullion.ledger.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Trades are booked against the LP; the quote-versus-hedge difference lands in house P&L. */
class CounterpartyBookingIntegrationTest extends IntegrationTestSupport {

    @Autowired
    LedgerService ledger;

    @Test
    void buyBooksTheLiquidityProviderAsCounterpartyAndThePnl() {
        buy("olga", "1000.00", "10.0000", "969.30", "96.47");

        assertThat(balance("olga", "EUR")).isEqualByComparingTo("30.70");
        assertThat(balance("olga", "XAU")).isEqualByComparingTo("10.0000");
        assertThat(balance("LP", "EUR")).isEqualByComparingTo("964.70");
        assertThat(balance("LP", "XAU")).isEqualByComparingTo("-10.0000");
        assertThat(balance("HOUSE-PNL", "EUR")).isEqualByComparingTo("4.60");
        assertThat(balance("HOUSE", "XAU")).isEqualByComparingTo("0");
    }

    @Test
    void sellReturnsEurosForMetal() {
        buy("paul", "1000.00", "10.0000", "969.30", "96.47");
        UUID sell = UUID.randomUUID();
        sendCommand("paul", "ReserveFunds", Map.of("orderId", sell, "customerId", "paul", "asset", "XAU",
                "amount", "4.0000"));
        assertThat(reply(sell).type()).isEqualTo("FundsReserved");

        sendCommand("paul", "BookTrade", Map.of("orderId", sell, "customerId", "paul", "side", "SELL",
                "metal", "XAU", "grams", "4.0000", "amountEur", "383.88", "hedgePricePerGram", "96.40"));

        assertThat(replies(sell, 2, Duration.ofSeconds(15))).extracting(Reply::type)
                .containsExactly("FundsReserved", "TradeBooked");
        assertThat(balance("paul", "EUR")).isEqualByComparingTo("414.58");
        assertThat(balance("paul", "XAU")).isEqualByComparingTo("6.0000");
        assertThat(balance("LP", "EUR")).isEqualByComparingTo("579.10");
        assertThat(balance("LP", "XAU")).isEqualByComparingTo("-6.0000");
        assertThat(balance("HOUSE-PNL", "EUR")).isEqualByComparingTo("6.32");
        assertThat(jdbc.sql("SELECT type FROM ledger_transactions WHERE reference = :r")
                .param("r", "order:" + sell).query(String.class).single()).isEqualTo("SELL");
    }

    @Test
    void tradeWithZeroPnlBooksWithoutAPnlPosting() {
        UUID order = buy("quinn", "100.00", "1.0000", "96.47", "96.47");

        assertThat(jdbc.sql("""
                        SELECT count(*) FROM postings p JOIN ledger_transactions t ON t.id = p.transaction_id
                         WHERE t.reference = :r
                        """).param("r", "order:" + order).query(Integer.class).single()).isEqualTo(4);
        assertThat(balance("HOUSE-PNL", "EUR")).isEqualByComparingTo("0");
    }

    @Test
    void tradeWhoseHedgeCostRoundsToZeroStillBooks() {
        ledger.deposit("sam", new BigDecimal("1.00"), "dep-sam");
        UUID order = UUID.randomUUID();
        sendCommand("sam", "ReserveFunds", Map.of("orderId", order, "customerId", "sam", "asset", "EUR",
                "amount", "0.01"));
        assertThat(reply(order).type()).isEqualTo("FundsReserved");

        sendCommand("sam", "BookTrade", Map.of("orderId", order, "customerId", "sam", "side", "BUY",
                "metal", "XAG", "grams", "0.0044", "amountEur", "0.01", "hedgePricePerGram", "1.13"));

        assertThat(replies(order, 2, Duration.ofSeconds(15))).extracting(Reply::type)
                .containsExactly("FundsReserved", "TradeBooked");
        assertThat(balance("sam", "XAG")).isEqualByComparingTo("0.0044");
        assertThat(balance("LP", "XAG")).isEqualByComparingTo("-0.0044");
        assertThat(balance("LP", "EUR")).isEqualByComparingTo("0");
        assertThat(balance("HOUSE-PNL", "EUR")).isEqualByComparingTo("0.01");
    }

    @Test
    void sellBookingMustMatchTheHeldGrams() {
        buy("rosa", "1000.00", "10.0000", "969.30", "96.47");
        UUID sell = UUID.randomUUID();
        sendCommand("rosa", "ReserveFunds", Map.of("orderId", sell, "customerId", "rosa", "asset", "XAU",
                "amount", "4.0000"));
        reply(sell);

        sendCommand("rosa", "BookTrade", Map.of("orderId", sell, "customerId", "rosa", "side", "SELL",
                "metal", "XAU", "grams", "3.0000", "amountEur", "287.91", "hedgePricePerGram", "96.40"));

        assertThat(deadLetters(sell, Duration.ofSeconds(15))).isEqualTo(1);
        assertThat(replies(sell, Integer.MAX_VALUE, Duration.ofSeconds(3))).extracting(Reply::type)
                .containsExactly("FundsReserved");
        assertThat(balance("rosa", "XAU")).isEqualByComparingTo("10.0000");
    }

    private UUID buy(String customer, String deposit, String grams, String total, String hedgePrice) {
        ledger.deposit(customer, new BigDecimal(deposit), "dep-" + customer);
        UUID order = UUID.randomUUID();
        sendCommand(customer, "ReserveFunds", Map.of("orderId", order, "customerId", customer, "asset", "EUR",
                "amount", total));
        assertThat(reply(order).type()).isEqualTo("FundsReserved");
        sendCommand(customer, "BookTrade", Map.of("orderId", order, "customerId", customer, "side", "BUY",
                "metal", "XAU", "grams", grams, "amountEur", total, "hedgePricePerGram", hedgePrice));
        assertThat(replies(order, 2, Duration.ofSeconds(15))).extracting(Reply::type)
                .containsExactly("FundsReserved", "TradeBooked");
        return order;
    }

    private BigDecimal balance(String owner, String asset) {
        return jdbc.sql("SELECT balance FROM accounts WHERE owner_id = :o AND asset = :a")
                .param("o", owner).param("a", asset).query(BigDecimal.class).single();
    }
}
