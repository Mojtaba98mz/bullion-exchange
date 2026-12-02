package io.github.mojtaba98mz.bullion.trading.order;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.hedge.HedgeFill;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {

    private final JdbcClient jdbc;
    private final Clock clock;

    public OrderRepository(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Inserts the order unless the customer already used its Idempotency-Key. A concurrent insert with the same key waits on the
     * unique index and then sees the conflict. A second order for the same quote fails with a
     * {@link org.springframework.dao.DuplicateKeyException}.
     *
     * @return {@code false} if an order with this key already exists
     */
    public boolean insertIfKeyIsNew(Order order) {
        Timestamp now = Timestamp.from(clock.instant());
        return jdbc.sql("""
                        INSERT INTO orders (id, customer_id, quote_id, idempotency_key, metal, side, grams, total,
                                            status, created_at, updated_at)
                        VALUES (:id, :customerId, :quoteId, :key, :metal, :side, :grams, :total, :status, :now, :now)
                        ON CONFLICT (customer_id, idempotency_key) DO NOTHING
                        """)
                .param("id", order.id())
                .param("customerId", order.customerId())
                .param("quoteId", order.quoteId())
                .param("key", order.idempotencyKey())
                .param("metal", order.metal().name())
                .param("side", order.side().name())
                .param("grams", order.grams())
                .param("total", order.total())
                .param("status", order.status().name())
                .param("now", now)
                .update() == 1;
    }

    public Optional<Order> findByIdempotencyKey(String customerId, String key) {
        return jdbc.sql("SELECT * FROM orders WHERE customer_id = :customerId AND idempotency_key = :key")
                .param("customerId", customerId)
                .param("key", key)
                .query(OrderRepository::map)
                .optional();
    }

    public Optional<Order> find(UUID id) {
        return jdbc.sql("SELECT * FROM orders WHERE id = :id")
                .param("id", id)
                .query(OrderRepository::map)
                .optional();
    }

    /** Moves the order on only if it is still in {@code from}: of two racing transitions, exactly one wins. */
    public boolean transition(UUID id, OrderStatus from, OrderStatus to) {
        return jdbc.sql("""
                        UPDATE orders SET status = :to, updated_at = :now
                         WHERE id = :id AND status = :from
                        """)
                .param("to", to.name())
                .param("from", from.name())
                .param("id", id)
                .param("now", Timestamp.from(clock.instant()))
                .update() == 1;
    }

    /** {@code FUNDS_RESERVED → HEDGED}, recording the fill in the same statement. */
    public boolean markHedged(UUID id, HedgeFill fill) {
        return jdbc.sql("""
                        UPDATE orders
                           SET status = 'HEDGED', hedge_fill_id = :fillId, hedge_price_per_gram = :price,
                               updated_at = :now
                         WHERE id = :id AND status = 'FUNDS_RESERVED'
                        """)
                .param("fillId", fill.fillId())
                .param("price", fill.pricePerGram())
                .param("id", id)
                .param("now", Timestamp.from(clock.instant()))
                .update() == 1;
    }

    private static Order map(ResultSet rs, int rowNum) throws SQLException {
        return new Order(
                rs.getObject("id", UUID.class),
                rs.getString("customer_id"),
                rs.getObject("quote_id", UUID.class),
                rs.getString("idempotency_key"),
                Metal.valueOf(rs.getString("metal")),
                Side.valueOf(rs.getString("side")),
                rs.getBigDecimal("grams"),
                rs.getBigDecimal("total"),
                OrderStatus.valueOf(rs.getString("status")));
    }
}
