package io.github.mojtaba98mz.bullion.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.account.Asset;
import io.github.mojtaba98mz.bullion.ledger.messages.FundsReserved;
import io.github.mojtaba98mz.bullion.ledger.messages.ReserveFunds;
import io.github.mojtaba98mz.bullion.ledger.messages.ReserveFundsReply;
import io.github.mojtaba98mz.bullion.ledger.posting.LedgerService;
import io.github.mojtaba98mz.bullion.ledger.support.Concurrently;
import io.github.mojtaba98mz.bullion.ledger.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class LedgerCommandsIntegrationTest extends IntegrationTestSupport {

    @Autowired
    LedgerService ledger;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void reserveThenBookMovesMoneyAndMetal() {
        ledger.deposit("alice", new BigDecimal("1000.00"), "dep-1");
        UUID order = UUID.randomUUID();

        sendCommand("alice", "ReserveFunds", Map.of("orderId", order, "customerId", "alice", "asset", "EUR", "amount", "964.50"));

        Reply reserved = reply(order);
        assertThat(reserved.type()).isEqualTo("FundsReserved");
        assertThat(reserved.payload().path("holdId").asString()).isNotBlank();
        assertThat(balances("alice").get("EUR")).containsExactly(new BigDecimal("1000.00000000"),
                new BigDecimal("35.50000000"));

        sendCommand("alice", "BookTrade", Map.of("orderId", order, "customerId", "alice", "metal", "XAU",
                "grams", "10.0000", "amountEur", "964.50", "side", "BUY", "hedgePricePerGram", "96.40"));

        List<Reply> replies = replies(order, 2, Duration.ofSeconds(15));
        assertThat(replies).extracting(Reply::type).containsExactly("FundsReserved", "TradeBooked");
        assertThat(replies.get(1).payload().path("transactionId").asString()).isNotBlank();
        assertThat(balances("alice").get("EUR")).containsExactly(new BigDecimal("35.50000000"),
                new BigDecimal("35.50000000"));
        assertThat(balances("alice").get("XAU")).containsExactly(new BigDecimal("10.00000000"),
                new BigDecimal("10.00000000"));
        assertThat(jdbc.sql("SELECT status FROM holds WHERE order_id = :o").param("o", order)
                .query(String.class).single()).isEqualTo("CAPTURED");
    }

    @Test
    void reservationBeyondAvailableFundsIsRejected() {
        ledger.deposit("bob", new BigDecimal("100.00"), "dep-2");
        UUID order = UUID.randomUUID();

        sendCommand("bob", "ReserveFunds", Map.of("orderId", order, "customerId", "bob", "asset", "EUR", "amount", "100.01"));

        Reply reply = reply(order);
        assertThat(reply.type()).isEqualTo("ReservationRejected");
        assertThat(reply.payload().path("reason").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(jdbc.sql("SELECT count(*) FROM holds WHERE status = 'HELD'").query(Integer.class).single()).isZero();
    }

    @Test
    void redeliveredCommandIsAppliedAndAnsweredOnce() {
        ledger.deposit("carol", new BigDecimal("500.00"), "dep-3");
        UUID order = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        String payload = json.writeValueAsString(
                Map.of("orderId", order, "customerId", "carol", "asset", "EUR", "amount", "100.00"));

        for (int i = 0; i < 3; i++) {
            sendCommand(messageId, "carol", "ReserveFunds", payload);
        }

        assertThat(replies(order, Integer.MAX_VALUE, Duration.ofSeconds(5))).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM holds").query(Integer.class).single()).isEqualTo(1);
        assertThat(balances("carol").get("EUR")[1]).isEqualByComparingTo("400.00");
    }

    @Test
    void concurrentReservationsNeverExceedAvailableFunds() throws Exception {
        ledger.deposit("dave", new BigDecimal("1000.00"), "dep-4");

        List<ReserveFundsReply> results = Concurrently.run(20, () -> transactions.execute(status ->
                ledger.reserve(new ReserveFunds(UUID.randomUUID(), "dave", Asset.EUR, new BigDecimal("100.00")))));

        assertThat(results).filteredOn(r -> r instanceof FundsReserved).hasSize(10);
        assertThat(balances("dave").get("EUR")[1]).isEqualByComparingTo("0.00");
    }

    @Test
    void unreadableCommandIsSkippedAndTheNextOneIsProcessed() {
        ledger.deposit("erin", new BigDecimal("50.00"), "dep-5");
        UUID order = UUID.randomUUID();

        sendCommand("erin", "Nonsense", Map.of("orderId", UUID.randomUUID()));
        sendCommand(UUID.randomUUID(), "erin", "ReserveFunds", "{not json");
        sendCommand("erin", "ReserveFunds", Map.of("orderId", order, "customerId", "erin", "asset", "EUR", "amount", "10.00"));

        assertThat(replies(order, 1, Duration.ofSeconds(20))).extracting(Reply::type)
                .containsExactly("FundsReserved");
    }

    @Test
    void reserveFundsForTheSameOrderUnderANewMessageIdAnswersWithTheOriginalHold() {
        ledger.deposit("gina", new BigDecimal("500.00"), "dep-6");
        UUID order = UUID.randomUUID();
        Map<String, Object> reserve = Map.of("orderId", order, "customerId", "gina", "asset", "EUR", "amount", "100.00");

        sendCommand("gina", "ReserveFunds", reserve);
        reply(order);
        sendCommand("gina", "ReserveFunds", reserve);

        List<Reply> replies = replies(order, 2, Duration.ofSeconds(15));
        assertThat(replies).extracting(Reply::type).containsExactly("FundsReserved", "FundsReserved");
        assertThat(replies.get(1).payload().path("holdId").asString())
                .isEqualTo(replies.get(0).payload().path("holdId").asString());
        assertThat(jdbc.sql("SELECT count(*) FROM holds").query(Integer.class).single()).isEqualTo(1);
        assertThat(balances("gina").get("EUR")[1]).isEqualByComparingTo("400.00");
    }

    @Test
    void bookTradeForTheSameOrderUnderANewMessageIdAnswersWithTheOriginalTransaction() {
        ledger.deposit("hank", new BigDecimal("1000.00"), "dep-7");
        UUID order = UUID.randomUUID();
        sendCommand("hank", "ReserveFunds", Map.of("orderId", order, "customerId", "hank", "asset", "EUR", "amount", "964.50"));
        reply(order);
        Map<String, Object> book = Map.of("orderId", order, "customerId", "hank", "metal", "XAU",
                "grams", "10.0000", "amountEur", "964.50", "side", "BUY", "hedgePricePerGram", "96.40");

        sendCommand("hank", "BookTrade", book);
        assertThat(replies(order, 2, Duration.ofSeconds(15))).hasSize(2);
        sendCommand("hank", "BookTrade", book);

        List<Reply> replies = replies(order, 3, Duration.ofSeconds(15));
        assertThat(replies).extracting(Reply::type).containsExactly("FundsReserved", "TradeBooked", "TradeBooked");
        assertThat(replies.get(2).payload().path("transactionId").asString())
                .isEqualTo(replies.get(1).payload().path("transactionId").asString());
        assertThat(balances("hank").get("XAU")[0]).isEqualByComparingTo("10.0000");
    }
}
