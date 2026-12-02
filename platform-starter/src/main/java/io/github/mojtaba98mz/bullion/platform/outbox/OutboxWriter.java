package io.github.mojtaba98mz.bullion.platform.outbox;

import java.util.UUID;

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
 */
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public OutboxWriter(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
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
                        INSERT INTO outbox_messages (id, topic, message_key, message_type, payload)
                        VALUES (:id, :topic, :key, :type, :payload)
                        """)
                .param("id", id)
                .param("topic", topic)
                .param("key", key)
                .param("type", type)
                .param("payload", json.writeValueAsString(payload))
                .update();
        return id;
    }
}
