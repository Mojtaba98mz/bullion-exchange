package io.github.mojtaba98mz.bullion.trading.order;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.platform.outbox.OutboxWriter;
import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.messages.ReserveFunds;
import io.github.mojtaba98mz.bullion.trading.quote.Quote;
import io.github.mojtaba98mz.bullion.trading.quote.QuoteRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderService {

    private final QuoteRepository quotes;
    private final OrderRepository orders;
    private final OutboxWriter outbox;
    private final TradingProperties properties;
    private final Clock clock;

    public OrderService(QuoteRepository quotes, OrderRepository orders, OutboxWriter outbox,
                        TradingProperties properties, Clock clock) {
        this.quotes = quotes;
        this.orders = orders;
        this.outbox = outbox;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Accepts a quote as an order and starts the trade saga by asking the ledger to reserve the funds.
     * The order and the {@code ReserveFunds} command are written in one transaction.
     *
     * <p>A repeat with the same Idempotency-Key returns the original order, even after the quote has expired.
     */
    @Transactional
    public PlacedOrder place(String customerId, UUID quoteId, String idempotencyKey) {
        Optional<Order> existing = orders.findByIdempotencyKey(customerId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), quoteId, idempotencyKey);
        }
        Quote quote = quotes.find(quoteId)
                .filter(q -> q.customerId().equals(customerId))
                .orElseThrow(() -> new QuoteNotFoundException(quoteId));
        if (quote.expiresAt().isBefore(clock.instant())) {
            throw new QuoteExpiredException(quoteId);
        }

        Order order = new Order(UUID.randomUUID(), customerId, quoteId, idempotencyKey, quote.metal(), quote.side(),
                quote.grams(), quote.total(), OrderStatus.ACCEPTED,
                clock.instant().plus(properties.hedge().validity()), null, null);
        boolean inserted;
        try {
            inserted = orders.insertIfKeyIsNew(order);
        } catch (DuplicateKeyException e) {
            throw new QuoteAlreadyOrderedException(quoteId);
        }
        if (!inserted) {
            // A concurrent request with the same key won the race.
            return replay(orders.findByIdempotencyKey(customerId, idempotencyKey).orElseThrow(), quoteId,
                    idempotencyKey);
        }
        outbox.append(properties.topics().ledgerCommands(), customerId, "ReserveFunds",
                new ReserveFunds(order.id(), customerId, "EUR", order.total()));
        return new PlacedOrder(order, true);
    }

    public Optional<Order> find(String customerId, UUID orderId) {
        return orders.find(orderId).filter(o -> o.customerId().equals(customerId));
    }

    private static PlacedOrder replay(Order order, UUID quoteId, String key) {
        if (!order.quoteId().equals(quoteId)) {
            throw new IdempotencyKeyReuseException(key);
        }
        return new PlacedOrder(order, false);
    }
}
