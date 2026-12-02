package io.github.mojtaba98mz.bullion.trading.order;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.hedge.HedgeOutcome;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;
import io.github.mojtaba98mz.bullion.trading.recovery.RecoveryBackoff;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Every transition is guarded on the current status, so of two racing transitions exactly one wins, and it resets
 * {@code next_attempt_at} to now + {@code trading.recovery.stuck-after}: an order that stops moving is picked up by
 * the recovery job.
 */
@Repository
public class OrderRepository {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TradingProperties properties;

    public OrderRepository(JdbcClient jdbc, Clock clock, TradingProperties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.properties = properties;
    }

    /**
     * Inserts the order unless the customer already used its Idempotency-Key. A concurrent insert with the same key
     * waits on the unique index and then sees the conflict. A second order for the same quote fails with a
     * {@link org.springframework.dao.DuplicateKeyException}.
     *
     * @return {@code false} if this customer already has an order with this key
     */
    public boolean insertIfKeyIsNew(Order order) {
        Instant now = clock.instant();
        return jdbc.sql("""
                        INSERT INTO orders (id, customer_id, quote_id, idempotency_key, metal, side, grams, total,
                                            status, hedge_valid_until, next_attempt_at, created_at, updated_at)
                        VALUES (:id, :customerId, :quoteId, :key, :metal, :side, :grams, :total, :status,
                                :hedgeValidUntil, :nextAttempt, :now, :now)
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
                .param("hedgeValidUntil", Timestamp.from(order.hedgeValidUntil()))
                .param("nextAttempt", Timestamp.from(now.plus(properties.recovery().stuckAfter())))
                .param("now", Timestamp.from(now))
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

    /**
     * Claims up to {@code limit} non-final orders whose {@code next_attempt_at} has passed, and pushes each one's next
     * attempt out by {@link RecoveryBackoff}. Must run in a transaction: {@code FOR UPDATE SKIP LOCKED} means
     * instances claiming at the same time get disjoint batches.
     */
    public List<Order> claimDue(int limit, Instant now) {
        List<Order> due = jdbc.sql("""
                        SELECT * FROM orders
                         WHERE status NOT IN ('FILLED', 'REJECTED') AND next_attempt_at <= :now
                         ORDER BY next_attempt_at
                         LIMIT :limit
                           FOR UPDATE SKIP LOCKED
                        """)
                .param("now", Timestamp.from(now))
                .param("limit", limit)
                .query(OrderRepository::map)
                .list();
        for (Order order : due) {
            int attempts = jdbc.sql("UPDATE orders SET attempts = attempts + 1 WHERE id = :id RETURNING attempts")
                    .param("id", order.id())
                    .query(Integer.class)
                    .single();
            jdbc.sql("UPDATE orders SET next_attempt_at = :next WHERE id = :id")
                    .param("next", Timestamp.from(now.plus(
                            RecoveryBackoff.delay(attempts, properties.recovery().maxBackoff()))))
                    .param("id", order.id())
                    .update();
        }
        return due;
    }

    /** Orders in {@code status} created before {@code createdBefore}. */
    public int countCreatedBefore(OrderStatus status, Instant createdBefore) {
        return jdbc.sql("SELECT count(*) FROM orders WHERE status = :status AND created_at < :before")
                .param("status", status.name())
                .param("before", Timestamp.from(createdBefore))
                .query(Integer.class)
                .single();
    }

    /** Pushes {@code next_attempt_at} out by {@code stuck-after} while the order is still in {@code status}. */
    public boolean touch(UUID id, OrderStatus status) {
        Instant now = clock.instant();
        return jdbc.sql("UPDATE orders SET next_attempt_at = :nextAttempt WHERE id = :id AND status = :status")
                .param("nextAttempt", Timestamp.from(now.plus(properties.recovery().stuckAfter())))
                .param("id", id)
                .param("status", status.name())
                .update() == 1;
    }

    public boolean transition(UUID id, OrderStatus from, OrderStatus to) {
        return move(id, from, to, "", null, null);
    }

    /** Moves the order on and records why it is being rejected. */
    public boolean reject(UUID id, OrderStatus from, OrderStatus to, RejectReason reason) {
        return move(id, from, to, ", reject_reason = :reason", "reason", reason.name());
    }

    /** {@code from → HEDGED}, recording the fill in the same statement. */
    public boolean markHedged(UUID id, OrderStatus from, HedgeOutcome.Filled fill) {
        Instant now = clock.instant();
        return jdbc.sql("""
                        UPDATE orders
                           SET status = 'HEDGED', hedge_fill_id = :fillId, hedge_price_per_gram = :price,
                               attempts = 0, next_attempt_at = :nextAttempt, updated_at = :now
                         WHERE id = :id AND status = :from
                        """)
                .param("fillId", fill.fillId())
                .param("price", fill.pricePerGram())
                .param("id", id)
                .param("from", from.name())
                .param("nextAttempt", Timestamp.from(now.plus(properties.recovery().stuckAfter())))
                .param("now", Timestamp.from(now))
                .update() == 1;
    }

    private boolean move(UUID id, OrderStatus from, OrderStatus to, String extraSet, String extraName,
                         Object extraValue) {
        Instant now = clock.instant();
        JdbcClient.StatementSpec statement = jdbc.sql("""
                        UPDATE orders
                           SET status = :to, attempts = 0, next_attempt_at = :nextAttempt, updated_at = :now%s
                         WHERE id = :id AND status = :from
                        """.formatted(extraSet))
                .param("to", to.name())
                .param("from", from.name())
                .param("id", id)
                .param("nextAttempt", Timestamp.from(now.plus(properties.recovery().stuckAfter())))
                .param("now", Timestamp.from(now));
        if (extraName != null) {
            statement = statement.param(extraName, extraValue);
        }
        return statement.update() == 1;
    }

    static Order map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp validUntil = rs.getTimestamp("hedge_valid_until");
        String reason = rs.getString("reject_reason");
        return new Order(
                rs.getObject("id", UUID.class),
                rs.getString("customer_id"),
                rs.getObject("quote_id", UUID.class),
                rs.getString("idempotency_key"),
                Metal.valueOf(rs.getString("metal")),
                Side.valueOf(rs.getString("side")),
                rs.getBigDecimal("grams"),
                rs.getBigDecimal("total"),
                OrderStatus.valueOf(rs.getString("status")),
                validUntil == null ? null : validUntil.toInstant(),
                reason == null ? null : RejectReason.valueOf(reason),
                rs.getBigDecimal("hedge_price_per_gram"),
                rs.getTimestamp("created_at").toInstant());
    }
}
