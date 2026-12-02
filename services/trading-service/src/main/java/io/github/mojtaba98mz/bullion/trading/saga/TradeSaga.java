package io.github.mojtaba98mz.bullion.trading.saga;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.platform.inbox.InboxGuard;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.hedge.HedgeFill;
import io.github.mojtaba98mz.bullion.trading.hedge.HedgeRequest;
import io.github.mojtaba98mz.bullion.trading.hedge.LiquidityProviderClient;
import io.github.mojtaba98mz.bullion.trading.messages.BookTrade;
import io.github.mojtaba98mz.bullion.trading.messages.FundsReserved;
import io.github.mojtaba98mz.bullion.trading.messages.OrderFilled;
import io.github.mojtaba98mz.bullion.trading.messages.OrderRejected;
import io.github.mojtaba98mz.bullion.trading.messages.ReservationRejected;
import io.github.mojtaba98mz.bullion.trading.messages.TradeBooked;
import io.github.mojtaba98mz.bullion.trading.order.Order;
import io.github.mojtaba98mz.bullion.trading.order.OrderRepository;
import io.github.mojtaba98mz.bullion.trading.order.OrderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Orchestrates a buy: reserve funds → hedge at the liquidity provider → book. Each reply from the ledger is
 * applied once (inbox) and moves the order with a guarded transition, so a duplicate or late reply changes nothing.
 *
 * <p>No database transaction is open while the provider is called: a slow provider must not hold a connection.
 */
@Component
public class TradeSaga {

    static final String CONSUMER = "trading-service";

    private static final Logger log = LoggerFactory.getLogger(TradeSaga.class);

    private final OrderRepository orders;
    private final InboxGuard inbox;
    private final OutboxWriter outbox;
    private final LiquidityProviderClient liquidityProvider;
    private final TransactionTemplate transactions;
    private final TradingProperties properties;
    private final Clock clock;

    public TradeSaga(OrderRepository orders, InboxGuard inbox, OutboxWriter outbox,
                     LiquidityProviderClient liquidityProvider, TransactionTemplate transactions,
                     TradingProperties properties, Clock clock) {
        this.orders = orders;
        this.inbox = inbox;
        this.outbox = outbox;
        this.liquidityProvider = liquidityProvider;
        this.transactions = transactions;
        this.properties = properties;
        this.clock = clock;
    }

    public void onFundsReserved(UUID messageId, FundsReserved reply) {
        Optional<Order> reserved = transactions.execute(status -> {
            if (!inbox.firstDelivery(CONSUMER, messageId)
                    || !orders.transition(reply.orderId(), OrderStatus.ACCEPTED, OrderStatus.FUNDS_RESERVED)) {
                return Optional.<Order>empty();
            }
            return orders.find(reply.orderId());
        });
        if (reserved == null || reserved.isEmpty()) {
            return;
        }
        Order order = reserved.get();

        HedgeFill fill;
        try {
            fill = liquidityProvider.hedge(new HedgeRequest(order.id(), order.metal(), order.side(), order.grams()));
        } catch (RuntimeException e) {
            // Milestone 2 resolves this: ask the provider whether it filled, then book or release.
            log.warn("Hedge for order {} failed; order stays FUNDS_RESERVED: {}", order.id(), e.toString());
            return;
        }

        transactions.executeWithoutResult(status -> {
            if (orders.markHedged(order.id(), fill)) {
                outbox.append(properties.topics().ledgerCommands(), order.customerId(), "BookTrade",
                        new BookTrade(order.id(), order.customerId(), order.metal(), order.grams(), order.total()));
            }
        });
    }

    public void onReservationRejected(UUID messageId, ReservationRejected reply) {
        transactions.executeWithoutResult(status -> {
            if (inbox.firstDelivery(CONSUMER, messageId)
                    && orders.transition(reply.orderId(), OrderStatus.ACCEPTED, OrderStatus.REJECTED)) {
                Order order = orders.find(reply.orderId()).orElseThrow();
                outbox.append(properties.topics().events(), order.customerId(), "OrderRejected",
                        new OrderRejected(order.id(), order.customerId(), reply.reason()));
            }
        });
    }

    public void onTradeBooked(UUID messageId, TradeBooked reply) {
        transactions.executeWithoutResult(status -> {
            if (inbox.firstDelivery(CONSUMER, messageId)
                    && orders.transition(reply.orderId(), OrderStatus.HEDGED, OrderStatus.FILLED)) {
                Order order = orders.find(reply.orderId()).orElseThrow();
                outbox.append(properties.topics().events(), order.customerId(), "OrderFilled",
                        new OrderFilled(order.id(), order.customerId(), order.metal(), order.side(), order.grams(),
                                order.total(), clock.instant()));
            }
        });
    }
}
