package io.github.mojtaba98mz.bullion.platform.messaging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;

/** A received record with the platform headers already read and checked. */
public record IncomingMessage(UUID id, String type, String key, String payload) {

    /**
     * @throws IllegalArgumentException if the record lacks a {@code message-id} or {@code message-type} header, or
     *                                  the id is not a UUID
     */
    public static IncomingMessage from(ConsumerRecord<String, String> record) {
        String id = header(record, PlatformHeaders.MESSAGE_ID);
        String type = header(record, PlatformHeaders.MESSAGE_TYPE);
        if (id == null || type == null) {
            throw new IllegalArgumentException("Record at " + record.topic() + "-" + record.partition() + "@"
                    + record.offset() + " lacks the message-id or message-type header");
        }
        return new IncomingMessage(UUID.fromString(id), type, record.key(), record.value());
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
