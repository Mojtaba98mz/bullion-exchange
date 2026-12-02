package io.github.mojtaba98mz.bullion.ledger.account;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    /** Counterparty of deposits. */
    public static final String HOUSE = "HOUSE";
    /** The liquidity provider: its balances are the house's hedged position. */
    public static final String LP = "LP";
    /** Where the difference between quote totals and hedge costs accumulates. */
    public static final String HOUSE_PNL = "HOUSE-PNL";

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Opens the customer's accounts for every asset if they do not exist yet. Safe to call concurrently. */
    public void ensureCustomerAccounts(String customerId) {
        for (Asset asset : Asset.values()) {
            jdbc.sql("""
                            INSERT INTO accounts (id, owner_id, asset, type)
                            VALUES (:id, :owner, :asset, 'CUSTOMER')
                            ON CONFLICT (owner_id, asset) DO NOTHING
                            """)
                    .param("id", UUID.randomUUID())
                    .param("owner", customerId)
                    .param("asset", asset.name())
                    .update();
        }
    }

    public UUID id(String ownerId, Asset asset) {
        return jdbc.sql("SELECT id FROM accounts WHERE owner_id = :owner AND asset = :asset")
                .param("owner", ownerId)
                .param("asset", asset.name())
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("No " + asset + " account for " + ownerId));
    }

    /**
     * Lowers the available balance by {@code amount} if that much is available, in one statement.
     * Concurrent reservations queue on the row lock instead of racing, so they can never jointly overspend.
     *
     * @return {@code false} if not enough was available
     */
    public boolean reserve(UUID accountId, BigDecimal amount) {
        return jdbc.sql("""
                        UPDATE accounts SET available = available - :amount
                         WHERE id = :id AND available >= :amount
                        """)
                .param("amount", amount)
                .param("id", accountId)
                .update() == 1;
    }

    /**
     * Moves balance and available balance in one guarded statement; customers can never go below zero, house
     * accounts can.
     *
     * @return {@code false} if the guard refused the change
     */
    public boolean applyDelta(UUID accountId, BigDecimal balanceDelta, BigDecimal availableDelta) {
        return jdbc.sql("""
                        UPDATE accounts
                           SET balance = balance + :balanceDelta, available = available + :availableDelta
                         WHERE id = :id
                           AND (type = 'HOUSE' OR (balance + :balanceDelta >= 0 AND available + :availableDelta >= 0))
                        """)
                .param("balanceDelta", balanceDelta)
                .param("availableDelta", availableDelta)
                .param("id", accountId)
                .update() == 1;
    }

    public List<Balance> balances(String ownerId) {
        return jdbc.sql("SELECT asset, balance, available FROM accounts WHERE owner_id = :owner ORDER BY asset")
                .param("owner", ownerId)
                .query((rs, n) -> new Balance(Asset.valueOf(rs.getString("asset")), rs.getBigDecimal("balance"),
                        rs.getBigDecimal("available")))
                .list();
    }
}
