package io.github.mojtaba98mz.bullion.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import io.github.mojtaba98mz.bullion.platform.inbox.InboxGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class InboxGuardIntegrationTest extends ContainersSupport {

    @Autowired
    InboxGuard inbox;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void secondDeliveryOfTheSameMessageIsRejected() {
        UUID id = UUID.randomUUID();

        assertThat(deliver("c1", id)).isTrue();
        assertThat(deliver("c1", id)).isFalse();
    }

    @Test
    void sameMessageIdIsNewForAnotherConsumer() {
        UUID id = UUID.randomUUID();

        assertThat(deliver("c1", id)).isTrue();
        assertThat(deliver("c2", id)).isTrue();
    }

    private boolean deliver(String consumer, UUID id) {
        return Boolean.TRUE.equals(transactions.execute(s -> inbox.firstDelivery(consumer, id)));
    }
}
