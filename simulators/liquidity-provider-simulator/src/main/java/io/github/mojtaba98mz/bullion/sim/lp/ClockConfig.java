package io.github.mojtaba98mz.bullion.sim.lp;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ClockConfig {

    /** Decides whether an order arrived after its validity; tests replace it. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
