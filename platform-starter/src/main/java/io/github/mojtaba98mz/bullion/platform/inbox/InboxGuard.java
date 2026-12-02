package io.github.mojtaba98mz.bullion.platform.inbox;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns at-least-once delivery into exactly-once effect.
 *
 * <p>Called inside the consumer's business transaction: the message id is recorded together with the effect, so
 * either both commit or neither does. A redelivered message finds its id already there and is skipped.
 */
public class InboxGuard {

    private final JdbcClient jdbc;

    public InboxGuard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return {@code true} if this consumer has not seen the message before and should apply it now */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstDelivery(String consumer, UUID messageId) {
        return jdbc.sql("""
                        INSERT INTO inbox_messages (consumer, message_id)
                        VALUES (:consumer, :messageId)
                        ON CONFLICT DO NOTHING
                        """)
                .param("consumer", consumer)
                .param("messageId", messageId)
                .update() == 1;
    }
}
