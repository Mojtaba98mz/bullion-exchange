package io.github.mojtaba98mz.bullion.platform.outbox;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records a message in the same database transaction as the change it describes.
 *
 * <p>Sending to Kafka from inside the business transaction would be a dual write: the database can commit while the
 * send fails (message lost), or the broker can accept a message for a change that then rolls back. An outbox row is
 * exactly as durable as the change itself; {@link OutboxRelay} delivers it afterwards.
 *
 * <p>The current trace context is stored with the message, so the relay can publish it as part of the request that
 * wrote it rather than as part of its own scheduled run.
 */
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Tracer tracer;
    private final Propagator propagator;

    /** {@code tracer} and {@code propagator} may be {@code null} when tracing is not configured. */
    public OutboxWriter(JdbcClient jdbc, JsonMapper json, Tracer tracer, Propagator propagator) {
        this.jdbc = jdbc;
        this.json = json;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /**
     * @param topic   destination topic
     * @param key     record key; messages with the same key stay in order
     * @param type    value of the {@code message-type} header
     * @param payload serialised as JSON
     * @return the message id, sent as the {@code message-id} header
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID append(String topic, String key, String type, Object payload) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO outbox_messages (id, topic, message_key, message_type, payload, trace_context)
                        VALUES (:id, :topic, :key, :type, :payload, :traceContext)
                        """)
                .param("id", id)
                .param("topic", topic)
                .param("key", key)
                .param("type", type)
                .param("payload", json.writeValueAsString(payload))
                .param("traceContext", currentTraceContext())
                .update();
        return id;
    }

    private String currentTraceContext() {
        if (tracer == null || propagator == null) {
            return null;
        }
        TraceContext context = tracer.currentTraceContext().context();
        if (context == null) {
            return null;
        }
        Map<String, String> carrier = new LinkedHashMap<>();
        propagator.inject(context, carrier, Map::put);
        return json.writeValueAsString(carrier);
    }
}
