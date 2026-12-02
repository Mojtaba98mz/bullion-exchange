package io.github.mojtaba98mz.bullion.trading.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class RecoveryBackoffTest {

    private static final Duration MAX = Duration.ofSeconds(60);

    @Test
    void backoffDoublesFromOneSecondUpToTheCap() {
        assertThat(RecoveryBackoff.delay(1, MAX)).isEqualTo(Duration.ofSeconds(1));
        assertThat(RecoveryBackoff.delay(2, MAX)).isEqualTo(Duration.ofSeconds(2));
        assertThat(RecoveryBackoff.delay(3, MAX)).isEqualTo(Duration.ofSeconds(4));
        assertThat(RecoveryBackoff.delay(6, MAX)).isEqualTo(Duration.ofSeconds(32));
        assertThat(RecoveryBackoff.delay(7, MAX)).isEqualTo(Duration.ofSeconds(60));
        assertThat(RecoveryBackoff.delay(20, MAX)).isEqualTo(Duration.ofSeconds(60));
    }
}
