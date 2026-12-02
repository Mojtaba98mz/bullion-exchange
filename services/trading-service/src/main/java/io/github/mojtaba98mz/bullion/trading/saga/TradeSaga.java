package io.github.mojtaba98mz.bullion.trading.saga;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.platform.inbox.InboxGuard;
import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.hedge.HedgeOutcome;
import io.github.mojtaba98mz.bullion.trading.hedge.HedgeRequest;
import io.github.mojtaba98mz.bullion.trading.hedge.LiquidityProviderClient;
import io.github.mojtaba98mz.bullion.trading.messages.Commands;
import io.github.mojtaba98mz.bullion.trading.messages.FundsReleased;
import io.github.mojtaba98mz.bullion.trading.messages.FundsReserved;
import io.github.mojtaba98mz.bullion.trading.messages.OrderFilled;
import io.github.mojtaba98mz.bullion.trading.messages.OrderRejected;
import io.github.mojtaba98mz.bullion.trading.messages.ReservationRejected;
import io.github.mojtaba98mz.bullion.trading.messages.TradeBooked;
import io.github.mojtaba98mz.bullion.trading.order.Order;
import io.github.mojtaba98mz.bullion.trading.order.OrderRepository;
import io.github.mojtaba98mz.bullion.trading.order.OrderStatus;
import io.github.mojtaba98mz.bullion.trading.order.RejectReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Orchestrates an order: reserve funds → hedge at the LP → book, or → release if the hedge definitively fails
 * (design m2 §4).
 *
 * <ul>
 *   <li>Every reply is applied once (inbox) through a guarded transition, so a duplicate, late or racing reply
 *       changes nothing.</li>
 *   <li>Every transition that needs another service writes that command to the outbox in the same transaction.</li>
 *   <li>{@code HEDGING} is committed before the LP is called, and no transaction is open during the call.</li>
 * </ul>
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
        Boolean reserved = transactions.execute(status -> inbox.firstDelivery(CONSUMER, messageId)
                && orders.transition(reply.orderId(), OrderStatus.ACCEPTED, OrderStatus.FUNDS_RESERVED));
        if (Boolean.TRUE.equals(reserved)) {
            hedge(reply.orderId());
        }
    }

    /** The hedge step, shared by the reply listener and the recovery job: {@code FUNDS_RESERVED → HEDGING → …}. */
    public void hedge(UUID orderId) {
        Optional<Order> hedging = transactions.execute(status ->
                orders.transition(orderId, OrderStatus.FUNDS_RESERVED, OrderStatus.HEDGING)
                        ? orders.find(orderId) : Optional.<Order>empty());
        if (hedging == null || hedging.isEmpty()) {
            return;
        }
        Order order = hedging.get();
        applyHedgeOutcome(order, OrderStatus.HEDGING, liquidityProvider.hedge(hedgeRequest(order)));
    }

    /** Moves the order on from {@code from} according to what the LP said. */
    void applyHedgeOutcome(Order order, OrderStatus from, HedgeOutcome outcome) {
        switch (outcome) {
            case HedgeOutcome.Filled fill -> transactions.executeWithoutResult(status -> {
                if (orders.markHedged(order.id(), from, fill)) {
                    outbox.append(properties.topics().ledgerCommands(), order.customerId(), "BookTrade",
                            Commands.bookTrade(order, fill.pricePerGram()));
                }
            });
            case HedgeOutcome.Rejected rejected -> release(order, from, rejected.reason());
            case HedgeOutcome.Unknown unknown -> markUnknown(order, from);
            case HedgeOutcome.NotFound notFound -> markUnknown(order, from);
        }
    }

    public void onReservationRejected(UUID messageId, ReservationRejected reply) {
        transactions.executeWithoutResult(status -> {
            if (inbox.firstDelivery(CONSUMER, messageId) && orders.reject(reply.orderId(), OrderStatus.ACCEPTED,
                    OrderStatus.REJECTED, RejectReason.INSUFFICIENT_FUNDS)) {
                Order order = orders.find(reply.orderId()).orElseThrow();
                outbox.append(properties.topics().events(), order.customerId(), "OrderRejected",
                        new OrderRejected(order.id(), order.customerId(), RejectReason.INSUFFICIENT_FUNDS.name()));
            }
        });
    }

    public void onFundsReleased(UUID messageId, FundsReleased reply) {
        transactions.executeWithoutResult(status -> {
            if (inbox.firstDelivery(CONSUMER, messageId)
                    && orders.transition(reply.orderId(), OrderStatus.RELEASING, OrderStatus.REJECTED)) {
                Order order = orders.find(reply.orderId()).orElseThrow();
                outbox.append(properties.topics().events(), order.customerId(), "OrderRejected",
                        new OrderRejected(order.id(), order.customerId(), order.rejectReason().name()));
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

    /**
     * Settles a hedge whose outcome is unknown by asking the LP (design m2 §5). Every path ends in an answer the LP
     * gave: found → book or release; not found while still valid → send the same request again (the LP deduplicates
     * on clientRef); not found after the validity → nothing can fill any more, so release as expired; no answer →
     * try again later.
     *
     * <p>"After the validity" is judged by when the LP was <em>asked</em>, read before the lookup, plus a clock-skew
     * margin. Reading the clock after the answer would let a lookup that ran inside the validity count as final while
     * a hedge still in flight fills at the LP.
     */
    public void resolveHedge(UUID orderId) {
        Order order = orders.find(orderId).orElse(null);
        if (order == null
                || (order.status() != OrderStatus.HEDGING && order.status() != OrderStatus.HEDGE_UNKNOWN)) {
            return;
        }
        Instant askedAt = clock.instant();
        HedgeOutcome outcome = liquidityProvider.lookup(hedgeRequest(order));
        if (!(outcome instanceof HedgeOutcome.NotFound)) {
            applyHedgeOutcome(order, order.status(), outcome);
            return;
        }
        if (askedAt.isAfter(order.hedgeValidUntil().plus(properties.hedge().clockSkew()))) {
            release(order, order.status(), RejectReason.HEDGE_EXPIRED);
            return;
        }
        // Re-send. Moving the order (or its next attempt) first keeps another instance from picking it up mid-send.
        boolean claimed = Boolean.TRUE.equals(transactions.execute(status -> order.status() == OrderStatus.HEDGE_UNKNOWN
                ? orders.transition(orderId, OrderStatus.HEDGE_UNKNOWN, OrderStatus.HEDGING)
                : orders.touch(orderId, OrderStatus.HEDGING)));
        if (!claimed) {
            return;
        }
        applyHedgeOutcome(order, OrderStatus.HEDGING, liquidityProvider.hedge(hedgeRequest(order)));
    }

    static HedgeRequest hedgeRequest(Order order) {
        return new HedgeRequest(order.id(), order.metal(), order.side(), order.grams(), order.hedgeValidUntil());
    }

    void release(Order order, OrderStatus from, RejectReason reason) {
        transactions.executeWithoutResult(status -> {
            if (orders.reject(order.id(), from, OrderStatus.RELEASING, reason)) {
                outbox.append(properties.topics().ledgerCommands(), order.customerId(), "ReleaseFunds",
                        Commands.releaseFunds(order));
            }
        });
    }

    private void markUnknown(Order order, OrderStatus from) {
        if (from == OrderStatus.HEDGING) {
            transactions.executeWithoutResult(status ->
                    orders.transition(order.id(), OrderStatus.HEDGING, OrderStatus.HEDGE_UNKNOWN));
        }
    }
}
