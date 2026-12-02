package io.github.mojtaba98mz.bullion.trading.recovery;

import java.time.Clock;
import java.util.Arrays;

import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.order.OrderRepository;
import io.github.mojtaba98mz.bullion.trading.order.OrderStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * {@code trading.orders.stuck{status}}: orders still non-final longer than {@code trading.recovery.alert-after} after
 * they were placed. Something to alert on: recovery keeps trying, but a person should look.
 */
@Component
class StuckOrdersMetrics {

    StuckOrdersMetrics(MeterRegistry registry, OrderRepository orders, TradingProperties properties, Clock clock) {
        Arrays.stream(OrderStatus.values()).filter(status -> !status.isFinal()).forEach(status ->
                Gauge.builder("trading.orders.stuck", () -> orders.countCreatedBefore(status,
                                clock.instant().minus(properties.recovery().alertAfter())))
                        .tag("status", status.name())
                        .description("Orders non-final for longer than trading.recovery.alert-after")
                        .register(registry));
    }
}
