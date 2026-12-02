package io.github.mojtaba98mz.bullion.platform.outbox;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.github.mojtaba98mz.bullion.platform.messaging.PlatformHeaders;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox rows to Kafka, at least once.
 *
 * <p>{@code FOR UPDATE SKIP LOCKED} lets every instance run the relay: each claims a disjoint batch instead of all
 * of them sending the same rows. A row is marked published only after the broker acknowledged it; a crash in
 * between means it is sent again, so consumers deduplicate on the {@code message-id} header.
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxProperties properties;

    public OutboxRelay(JdbcClient jdbc, TransactionTemplate transactions, KafkaTemplate<String, String> kafka,
                       OutboxProperties properties) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.kafka = kafka;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${platform.outbox.poll-interval-ms:200}")
    public void publishScheduled() {
        try {
            publishPending();
        } catch (RuntimeException e) {
            // The batch rolled back and stays unpublished; the next run retries it.
            log.warn("Outbox relay failed, will retry: {}", e.toString());
        }
    }

    /** Publishes one batch. @return the number of messages published */
    public int publishPending() {
        Integer published = transactions.execute(status -> publishBatch());
        return published == null ? 0 : published;
    }

    private int publishBatch() {
        List<PendingMessage> batch = jdbc.sql("""
                        SELECT id, topic, message_key, message_type, payload
                          FROM outbox_messages
                         WHERE published_at IS NULL
                         ORDER BY created_at
                         LIMIT :limit
                           FOR UPDATE SKIP LOCKED
                        """)
                .param("limit", properties.batchSize())
                .query((rs, rowNum) -> new PendingMessage(
                        rs.getObject("id", UUID.class),
                        rs.getString("topic"),
                        rs.getString("message_key"),
                        rs.getString("message_type"),
                        rs.getString("payload")))
                .list();

        for (PendingMessage message : batch) {
            send(message);
            jdbc.sql("UPDATE outbox_messages SET published_at = now() WHERE id = :id")
                    .param("id", message.id())
                    .update();
        }
        return batch.size();
    }

    private void send(PendingMessage message) {
        ProducerRecord<String, String> record =
                new ProducerRecord<>(message.topic(), message.key(), message.payload());
        record.headers().add(PlatformHeaders.MESSAGE_ID, message.id().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add(PlatformHeaders.MESSAGE_TYPE, message.type().getBytes(StandardCharsets.UTF_8));
        try {
            kafka.send(record).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing " + message.id(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Could not publish " + message.id(), e);
        }
    }

    private record PendingMessage(UUID id, String topic, String key, String type, String payload) {
    }
}
