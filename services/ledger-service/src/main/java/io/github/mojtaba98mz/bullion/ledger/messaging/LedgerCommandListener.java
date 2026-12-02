package io.github.mojtaba98mz.bullion.ledger.messaging;

import io.github.mojtaba98mz.bullion.ledger.messages.BookTrade;
import io.github.mojtaba98mz.bullion.ledger.messages.ReleaseFunds;
import io.github.mojtaba98mz.bullion.ledger.messages.ReserveFunds;
import io.github.mojtaba98mz.bullion.ledger.posting.LedgerService;
import io.github.mojtaba98mz.bullion.platform.inbox.InboxGuard;
import io.github.mojtaba98mz.bullion.platform.messaging.IncomingMessage;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Applies commands from {@code ledger.commands}, each exactly once.
 *
 * <p>One database transaction per record: the inbox entry, the ledger change and the reply in the outbox commit
 * together. A redelivered command finds its id in the inbox and is skipped — its reply is already in the outbox.
 */
@Component
class LedgerCommandListener {

    private static final Logger log = LoggerFactory.getLogger(LedgerCommandListener.class);
    private static final String CONSUMER = "ledger-service";

    private final LedgerService ledger;
    private final InboxGuard inbox;
    private final OutboxWriter outbox;
    private final JsonMapper json;
    private final String repliesTopic;

    LedgerCommandListener(LedgerService ledger, InboxGuard inbox, OutboxWriter outbox, JsonMapper json,
                          @Value("${ledger.topics.replies}") String repliesTopic) {
        this.ledger = ledger;
        this.inbox = inbox;
        this.outbox = outbox;
        this.json = json;
        this.repliesTopic = repliesTopic;
    }

    @KafkaListener(topics = "${ledger.topics.commands}", groupId = CONSUMER)
    @Transactional
    public void onCommand(ConsumerRecord<String, String> record) {
        IncomingMessage message = IncomingMessage.from(record);
        if (!inbox.firstDelivery(CONSUMER, message.id())) {
            log.debug("Skipping redelivered command {}", message.id());
            return;
        }
        switch (message.type()) {
            case "ReserveFunds" -> {
                ReserveFunds command = json.readValue(message.payload(), ReserveFunds.class);
                reply(command.customerId(), ledger.reserve(command));
            }
            case "BookTrade" -> {
                BookTrade command = json.readValue(message.payload(), BookTrade.class);
                reply(command.customerId(), ledger.bookTrade(command));
            }
            case "ReleaseFunds" -> {
                ReleaseFunds command = json.readValue(message.payload(), ReleaseFunds.class);
                reply(command.customerId(), ledger.release(command));
            }
            default -> log.warn("Ignoring command {} of unknown type {}", message.id(), message.type());
        }
    }

    private void reply(String customerId, Object reply) {
        outbox.append(repliesTopic, customerId, reply.getClass().getSimpleName(), reply);
    }
}
