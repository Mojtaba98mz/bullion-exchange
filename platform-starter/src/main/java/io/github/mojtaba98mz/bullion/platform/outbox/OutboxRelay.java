package io.github.mojtaba98mz.bullion.platform.outbox;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.github.mojtaba98mz.bullion.platform.messaging.PlatformHeaders;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes outbox rows to Kafka, at least once.
 *
 * <p>{@code FOR UPDATE SKIP LOCKED} lets every instance run the relay: each claims a disjoint batch instead of all
 * of them sending the same rows. A row is marked published only after the broker acknowledged it; a crash in
 * between means it is sent again, so consumers deduplicate on the {@code message-id} header.
 *
 * <p>Each message is sent inside a span restored from the trace context stored with it, so the producer span and
 * the {@code traceparent} header continue the trace of the request that wrote the message.
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxProperties properties;
    private final JsonMapper json;
    private final Tracer tracer;
    private final Propagator propagator;

    /** {@code tracer} and {@code propagator} may be {@code null} when tracing is not configured. */
    public OutboxRelay(JdbcClient jdbc, TransactionTemplate transactions, KafkaTemplate<String, String> kafka,
                       OutboxProperties properties, JsonMapper json, Tracer tracer, Propagator propagator) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.kafka = kafka;
        this.properties = properties;
        this.json = json;
        this.tracer = tracer;
        this.propagator = propagator;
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
                        SELECT id, topic, message_key, message_type, payload, trace_context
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
                        rs.getString("payload"),
                        rs.getString("trace_context")))
                .list();

        for (PendingMessage message : batch) {
            sendInOriginalTrace(message);
            jdbc.sql("UPDATE outbox_messages SET published_at = now() WHERE id = :id")
                    .param("id", message.id())
                    .update();
        }
        return batch.size();
    }

    private void sendInOriginalTrace(PendingMessage message) {
        if (message.traceContext() == null || tracer == null || propagator == null) {
            send(message);
            return;
        }
        Map<String, String> carrier = json.readValue(message.traceContext(), new TypeReference<>() {
        });
        Span span = propagator.extract(carrier, Map::get).name("outbox publish " + message.type()).start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            send(message);
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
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

    private record PendingMessage(UUID id, String topic, String key, String type, String payload,
                                  String traceContext) {
    }
}
