package io.github.mojtaba98mz.bullion.trading.recovery;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Kept apart from the job so tests can switch the background schedule off. */
@Component
@ConditionalOnProperty(name = "trading.recovery.enabled", matchIfMissing = true)
class OrderRecoverySchedule {

    private final OrderRecovery recovery;

    OrderRecoverySchedule(OrderRecovery recovery) {
        this.recovery = recovery;
    }

    @Scheduled(fixedDelayString = "${trading.recovery.interval-ms:1000}")
    void recover() {
        recovery.recoverDue();
    }
}
