package io.github.mojtaba98mz.bullion.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import io.github.mojtaba98mz.bullion.platform.TestApplication.Ping;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxRelay;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

/** The scheduled relay is effectively off here, so only the relays this test starts compete for the rows. */
@SpringBootTest(properties = "platform.outbox.poll-interval-ms=3600000")
class OutboxConcurrencyIntegrationTest extends ContainersSupport {

    @Autowired
    OutboxWriter outbox;

    @Autowired
    OutboxRelay relay;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void concurrentRelaysPublishEveryMessageExactlyOnce() throws Exception {
        String topic = uniqueTopic("t-concurrent");
        for (int i = 0; i < 200; i++) {
            int n = i;
            transactions.executeWithoutResult(status -> outbox.append(topic, "k" + (n % 7), "Ping", new Ping("m" + n)));
        }

        Concurrently.run(4, () -> {
            int published;
            do {
                published = relay.publishPending();
            } while (published > 0);
            return null;
        });

        List<ConsumerRecord<String, String>> records = readAll(topic, Duration.ofSeconds(5));
        assertThat(records).hasSize(200);
        assertThat(records.stream().map(r -> header(r, "message-id")).distinct()).hasSize(200);
    }
}
