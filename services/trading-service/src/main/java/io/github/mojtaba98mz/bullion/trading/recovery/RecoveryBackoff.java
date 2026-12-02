package io.github.mojtaba98mz.bullion.trading.recovery;

import java.time.Duration;

/** Pause before the next recovery attempt on one order: 1 s, 2 s, 4 s, … up to {@code max}. */
public final class RecoveryBackoff {

    private RecoveryBackoff() {
    }

    /** @param attempts attempts made so far, including the one just claimed (≥ 1) */
    public static Duration delay(int attempts, Duration max) {
        int exponent = Math.min(Math.max(attempts - 1, 0), 30);
        Duration delay = Duration.ofSeconds(1L << exponent);
        return delay.compareTo(max) > 0 ? max : delay;
    }
}
