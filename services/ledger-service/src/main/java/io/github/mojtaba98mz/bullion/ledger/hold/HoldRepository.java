package io.github.mojtaba98mz.bullion.ledger.hold;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class HoldRepository {

    private static final String COLUMNS = "id, order_id, account_id, amount, status";

    private final JdbcClient jdbc;

    public HoldRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insert(UUID orderId, UUID accountId, BigDecimal amount, HoldStatus status) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO holds (id, order_id, account_id, amount, status)
                        VALUES (:id, :orderId, :accountId, :amount, :status)
                        """)
                .param("id", id)
                .param("orderId", orderId)
                .param("accountId", accountId)
                .param("amount", amount)
                .param("status", status.name())
                .update();
        return id;
    }

    public Optional<Hold> findByOrder(UUID orderId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds WHERE order_id = :orderId")
                .param("orderId", orderId)
                .query(HoldRepository::map)
                .optional();
    }

    /** Marks the order's hold captured, only if it is still held. Empty if there is no such hold. */
    public Optional<Hold> capture(UUID orderId) {
        return moveHeld(orderId, HoldStatus.CAPTURED);
    }

    /** Marks the order's hold released, only if it is still held. Empty if there is no such hold. */
    public Optional<Hold> release(UUID orderId) {
        return moveHeld(orderId, HoldStatus.RELEASED);
    }

    private Optional<Hold> moveHeld(UUID orderId, HoldStatus to) {
        return jdbc.sql("UPDATE holds SET status = :to, updated_at = now() "
                        + "WHERE order_id = :orderId AND status = 'HELD' RETURNING " + COLUMNS)
                .param("to", to.name())
                .param("orderId", orderId)
                .query(HoldRepository::map)
                .optional();
    }

    private static Hold map(ResultSet rs, int rowNum) throws SQLException {
        return new Hold(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getObject("account_id", UUID.class), rs.getBigDecimal("amount"),
                HoldStatus.valueOf(rs.getString("status")));
    }
}
