package io.github.mojtaba98mz.bullion.trading.recovery;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.messages.Commands;
import io.github.mojtaba98mz.bullion.trading.order.Order;
import io.github.mojtaba98mz.bullion.trading.order.OrderRepository;
import io.github.mojtaba98mz.bullion.trading.saga.TradeSaga;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Resumes orders that stopped moving — after a crash, a lost reply, an unreachable LP — from their saved state
 * (design m2 §6). Safe on every instance: each claims a disjoint batch, and a recovery step racing a live reply goes
 * through the same guarded transitions, while the ledger and the LP are idempotent by order.
 */
@Component
public class OrderRecovery {

    private static final Logger log = LoggerFactory.getLogger(OrderRecovery.class);

    private final OrderRepository orders;
    private final TradeSaga saga;
    private final OutboxWriter outbox;
    private final TransactionTemplate transactions;
    private final TradingProperties properties;
    private final Clock clock;

    public OrderRecovery(OrderRepository orders, TradeSaga saga, OutboxWriter outbox,
                         TransactionTemplate transactions, TradingProperties properties, Clock clock) {
        this.orders = orders;
        this.saga = saga;
        this.outbox = outbox;
        this.transactions = transactions;
        this.properties = properties;
        this.clock = clock;
    }

    /** @return how many orders were claimed */
    public int recoverDue() {
        List<Order> due = transactions.execute(status ->
                orders.claimDue(properties.recovery().batchSize(), clock.instant()));
        if (due == null) {
            return 0;
        }
        Instant stuckSince = clock.instant().minus(properties.recovery().alertAfter());
        for (Order order : due) {
            try {
                resume(order, stuckSince);
            } catch (RuntimeException e) {
                log.warn("Recovery of order {} in {} failed, will retry: {}", order.id(), order.status(),
                        e.toString());
            }
        }
        return due.size();
    }

    private void resume(Order order, Instant stuckSince) {
        if (order.createdAt().isBefore(stuckSince)) {
            log.warn("Order {} placed at {} is still {}", order.id(), order.createdAt(), order.status());
        }
        String commands = properties.topics().ledgerCommands();
        switch (order.status()) {
            case ACCEPTED -> transactions.executeWithoutResult(status ->
                    outbox.append(commands, order.customerId(), "ReserveFunds", Commands.reserveFunds(order)));
            case FUNDS_RESERVED -> saga.hedge(order.id());
            case HEDGING, HEDGE_UNKNOWN -> saga.resolveHedge(order.id());
            case HEDGED -> transactions.executeWithoutResult(status -> outbox.append(commands, order.customerId(),
                    "BookTrade", Commands.bookTrade(order, order.hedgePricePerGram())));
            case RELEASING -> transactions.executeWithoutResult(status ->
                    outbox.append(commands, order.customerId(), "ReleaseFunds", Commands.releaseFunds(order)));
            case FILLED, REJECTED -> {
            }
        }
    }
}
