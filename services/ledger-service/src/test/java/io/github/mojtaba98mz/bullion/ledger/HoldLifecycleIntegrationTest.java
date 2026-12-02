package io.github.mojtaba98mz.bullion.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.posting.LedgerService;
import io.github.mojtaba98mz.bullion.ledger.support.IntegrationTestSupport;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Holds on any asset, rejections remembered per order, and release. */
class HoldLifecycleIntegrationTest extends IntegrationTestSupport {

    @Autowired
    LedgerService ledger;

    @Test
    void rejectedReservationIsRememberedForTheOrder() {
        ledger.deposit("ivy", new BigDecimal("100.00"), "dep-1");
        UUID order = UUID.randomUUID();
        Map<String, Object> reserve = Map.of("orderId", order, "customerId", "ivy", "asset", "EUR", "amount", "150.00");

        sendCommand("ivy", "ReserveFunds", reserve);
        assertThat(reply(order).type()).isEqualTo("ReservationRejected");
        ledger.deposit("ivy", new BigDecimal("100.00"), "dep-2");
        sendCommand("ivy", "ReserveFunds", reserve);

        List<Reply> replies = replies(order, 2, Duration.ofSeconds(15));
        assertThat(replies).extracting(Reply::type).containsExactly("ReservationRejected", "ReservationRejected");
        assertThat(heldHolds()).isZero();
        assertThat(balances("ivy").get("EUR")[1]).isEqualByComparingTo("200.00");
    }

    @Test
    void metalReservationHoldsGrams() {
        buyTenGramsOfGold("jack");
        UUID order = UUID.randomUUID();

        sendCommand("jack", "ReserveFunds", Map.of("orderId", order, "customerId", "jack", "asset", "XAU",
                "amount", "4.0000"));

        assertThat(reply(order).type()).isEqualTo("FundsReserved");
        assertThat(balances("jack").get("XAU")[0]).isEqualByComparingTo("10.0000");
        assertThat(balances("jack").get("XAU")[1]).isEqualByComparingTo("6.0000");
    }

    @Test
    void metalReservationBeyondHoldingsIsRejected() {
        ledger.deposit("kate", new BigDecimal("100.00"), "dep-1");
        UUID order = UUID.randomUUID();

        sendCommand("kate", "ReserveFunds", Map.of("orderId", order, "customerId", "kate", "asset", "XAU",
                "amount", "1.0000"));

        Reply reply = reply(order);
        assertThat(reply.type()).isEqualTo("ReservationRejected");
        assertThat(reply.payload().path("reason").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(balances("kate").get("XAU")[0]).isEqualByComparingTo("0");
    }

    @Test
    void releaseRestoresTheAvailableBalance() {
        ledger.deposit("liam", new BigDecimal("1000.00"), "dep-1");
        UUID order = UUID.randomUUID();
        sendCommand("liam", "ReserveFunds", Map.of("orderId", order, "customerId", "liam", "asset", "EUR",
                "amount", "300.00"));
        reply(order);

        sendCommand("liam", "ReleaseFunds", Map.of("orderId", order, "customerId", "liam"));

        assertThat(replies(order, 2, Duration.ofSeconds(15))).extracting(Reply::type)
                .containsExactly("FundsReserved", "FundsReleased");
        assertThat(balances("liam").get("EUR")[1]).isEqualByComparingTo("1000.00");
        assertThat(holdStatus(order)).isEqualTo("RELEASED");
    }

    @Test
    void releaseIsIdempotent() {
        ledger.deposit("mia", new BigDecimal("1000.00"), "dep-1");
        UUID order = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        sendCommand("mia", "ReserveFunds", Map.of("orderId", order, "customerId", "mia", "asset", "EUR",
                "amount", "300.00"));
        reply(order);

        sendCommand("mia", "ReleaseFunds", Map.of("orderId", order, "customerId", "mia"));
        sendCommand("mia", "ReleaseFunds", Map.of("orderId", order, "customerId", "mia"));
        sendCommand("mia", "ReleaseFunds", Map.of("orderId", unknown, "customerId", "mia"));

        assertThat(replies(order, 3, Duration.ofSeconds(15))).extracting(Reply::type)
                .containsExactly("FundsReserved", "FundsReleased", "FundsReleased");
        assertThat(reply(unknown).type()).isEqualTo("FundsReleased");
        assertThat(balances("mia").get("EUR")[1]).isEqualByComparingTo("1000.00");
    }

    @Test
    void releasingABookedOrderGoesToTheDeadLetterTopic() {
        UUID order = buyTenGramsOfGold("noah");

        sendCommand("noah", "ReleaseFunds", Map.of("orderId", order, "customerId", "noah"));

        assertThat(deadLetters(order, Duration.ofSeconds(15))).isEqualTo(1);
        assertThat(replies(order, Integer.MAX_VALUE, Duration.ofSeconds(3))).extracting(Reply::type)
                .containsExactly("FundsReserved", "TradeBooked");
        assertThat(balances("noah").get("EUR")[0]).isEqualByComparingTo("35.50");
        assertThat(holdStatus(order)).isEqualTo("CAPTURED");
    }

    /** Deposits 1000.00 and books a buy of 10 g XAU for 964.50; returns the order id. */
    private UUID buyTenGramsOfGold(String customer) {
        ledger.deposit(customer, new BigDecimal("1000.00"), "dep-buy");
        UUID order = UUID.randomUUID();
        sendCommand(customer, "ReserveFunds", Map.of("orderId", order, "customerId", customer, "asset", "EUR",
                "amount", "964.50"));
        reply(order);
        sendCommand(customer, "BookTrade", Map.of("orderId", order, "customerId", customer, "metal", "XAU",
                "grams", "10.0000", "amountEur", "964.50"));
        assertThat(replies(order, 2, Duration.ofSeconds(15))).hasSize(2);
        return order;
    }

    private int heldHolds() {
        return jdbc.sql("SELECT count(*) FROM holds WHERE status = 'HELD'").query(Integer.class).single();
    }

    private String holdStatus(UUID order) {
        return jdbc.sql("SELECT status FROM holds WHERE order_id = :o").param("o", order).query(String.class)
                .single();
    }

    /** Records on ledger.commands.DLT about the order. */
    private int deadLetters(UUID order, Duration timeout) {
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
