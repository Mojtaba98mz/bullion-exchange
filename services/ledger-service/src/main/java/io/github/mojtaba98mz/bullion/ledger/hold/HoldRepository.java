package io.github.mojtaba98mz.bullion.ledger.hold;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class HoldRepository {

    private final JdbcClient jdbc;

    public HoldRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insert(UUID orderId, UUID accountId, BigDecimal amount) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO holds (id, order_id, account_id, amount, status)
                        VALUES (:id, :orderId, :accountId, :amount, 'HELD')
                        """)
                .param("id", id)
                .param("orderId", orderId)
                .param("accountId", accountId)
                .param("amount", amount)
                .update();
        return id;
    }

    public Optional<Hold> findByOrder(UUID orderId) {
        return jdbc.sql("SELECT id, order_id, account_id, amount FROM holds WHERE order_id = :orderId")
                .param("orderId", orderId)
                .query((rs, n) -> new Hold(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                        rs.getObject("account_id", UUID.class), rs.getBigDecimal("amount")))
                .optional();
    }

    /** Marks the order's hold captured, only if it is still held. Empty if there is no such hold. */
    public Optional<Hold> capture(UUID orderId) {
        return jdbc.sql("""
                        UPDATE holds SET status = 'CAPTURED', updated_at = now()
                         WHERE order_id = :orderId AND status = 'HELD'
                        RETURNING id, order_id, account_id, amount
                        """)
                .param("orderId", orderId)
                .query((rs, n) -> new Hold(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                        rs.getObject("account_id", UUID.class), rs.getBigDecimal("amount")))
                .optional();
    }
}
