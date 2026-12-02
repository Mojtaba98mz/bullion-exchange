package io.github.mojtaba98mz.bullion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.platform.TestApplication.Ping;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class OutboxIntegrationTest extends ContainersSupport {

    @Autowired
    OutboxWriter outbox;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    JdbcClient jdbc;

    @Test
    void appendedMessageIsPublishedWithItsIdAndType() {
        String topic = uniqueTopic("t1");

        UUID id = transactions.execute(status -> outbox.append(topic, "alice", "Ping", new Ping("hello")));

        List<ConsumerRecord<String, String>> records = read(topic, 1, Duration.ofSeconds(15));
        assertThat(records).hasSize(1);
        ConsumerRecord<String, String> record = records.getFirst();
        assertThat(record.key()).isEqualTo("alice");
        assertThat(record.value()).isEqualTo("{\"text\":\"hello\"}");
        assertThat(header(record, "message-id")).isEqualTo(id.toString());
        assertThat(header(record, "message-type")).isEqualTo("Ping");
        assertThat(jdbc.sql("SELECT published_at IS NOT NULL FROM outbox_messages WHERE id = :id")
                .param("id", id).query(Boolean.class).single()).isTrue();
    }

    @Test
    void rolledBackTransactionPublishesNothing() {
        String topic = uniqueTopic("t-rollback");

        transactions.executeWithoutResult(status -> {
            outbox.append(topic, "alice", "Ping", new Ping("never"));
            status.setRollbackOnly();
        });

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_messages WHERE topic = :topic")
                .param("topic", topic).query(Integer.class).single()).isZero();
        assertThat(readAll(topic, Duration.ofSeconds(2))).isEmpty();
    }

    @Test
    void appendOutsideATransactionFails() {
        assertThatThrownBy(() -> outbox.append(uniqueTopic("t-notx"), "alice", "Ping", new Ping("x")))
                .isInstanceOf(IllegalTransactionStateException.class);
    }
}
