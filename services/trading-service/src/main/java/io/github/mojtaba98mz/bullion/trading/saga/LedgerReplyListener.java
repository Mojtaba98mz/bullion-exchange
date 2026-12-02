package io.github.mojtaba98mz.bullion.trading.saga;

import io.github.mojtaba98mz.bullion.platform.messaging.IncomingMessage;
import io.github.mojtaba98mz.bullion.trading.messages.FundsReleased;
import io.github.mojtaba98mz.bullion.trading.messages.FundsReserved;
import io.github.mojtaba98mz.bullion.trading.messages.ReservationRejected;
import io.github.mojtaba98mz.bullion.trading.messages.TradeBooked;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class LedgerReplyListener {

    private static final Logger log = LoggerFactory.getLogger(LedgerReplyListener.class);

    private final TradeSaga saga;
    private final JsonMapper json;

    LedgerReplyListener(TradeSaga saga, JsonMapper json) {
        this.saga = saga;
        this.json = json;
    }

    @KafkaListener(topics = "${trading.topics.ledger-replies}", groupId = TradeSaga.CONSUMER)
    void onReply(ConsumerRecord<String, String> record) {
        IncomingMessage message = IncomingMessage.from(record);
        switch (message.type()) {
            case "FundsReserved" -> saga.onFundsReserved(message.id(),
                    json.readValue(message.payload(), FundsReserved.class));
            case "ReservationRejected" -> saga.onReservationRejected(message.id(),
                    json.readValue(message.payload(), ReservationRejected.class));
            case "TradeBooked" -> saga.onTradeBooked(message.id(),
                    json.readValue(message.payload(), TradeBooked.class));
            case "FundsReleased" -> saga.onFundsReleased(message.id(),
                    json.readValue(message.payload(), FundsReleased.class));
            default -> log.warn("Ignoring reply {} of unknown type {}", message.id(), message.type());
        }
    }
}
