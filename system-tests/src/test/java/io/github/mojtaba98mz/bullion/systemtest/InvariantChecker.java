package io.github.mojtaba98mz.bullion.systemtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Platform-wide invariants (design m2 §9), read straight from the ledger and trading databases and the LP simulator.
 * Checked after every system test, whatever the test did.
 */
final class InvariantChecker {

    private InvariantChecker() {
    }

    static void assertAll() {
        // 5. Nothing is left in flight.
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500)).untilAsserted(() ->
                assertThat(count("trading", "SELECT count(*) FROM orders WHERE status NOT IN ('FILLED', 'REJECTED')"))
                        .as("orders still non-final").isZero());
        // 1. Every asset's postings sum to zero.
        assertThat(count("ledger", "SELECT count(*) FROM (SELECT asset FROM postings GROUP BY asset "
                + "HAVING sum(amount) <> 0) u")).as("assets whose postings do not sum to zero").isZero();
        // 2. Every balance equals its postings.
        assertThat(count("ledger", """
                SELECT count(*) FROM accounts a
                  LEFT JOIN (SELECT account_id, sum(amount) AS total FROM postings GROUP BY account_id) p
                    ON p.account_id = a.id
                 WHERE a.balance <> coalesce(p.total, 0)
                """)).as("balances that differ from their postings").isZero();
        // 3. Every customer's available balance is balance minus held funds.
        assertThat(count("ledger", """
                SELECT count(*) FROM accounts a
                  LEFT JOIN (SELECT account_id, sum(amount) AS held FROM holds WHERE status = 'HELD'
                              GROUP BY account_id) h ON h.account_id = a.id
                 WHERE a.type = 'CUSTOMER' AND a.available <> a.balance - coalesce(h.held, 0)
                """)).as("customers whose available balance is wrong").isZero();
        // 4. The ledger's LP accounts match what the LP says the house holds and owes.
        Map<String, LpAdmin.Position> positions = LpAdmin.positions();
        BigDecimal eurOwed = BigDecimal.ZERO;
        for (Map.Entry<String, LpAdmin.Position> position : positions.entrySet()) {
            BigDecimal ledgerGrams = lpBalance(position.getKey());
            assertThat(ledgerGrams.add(position.getValue().grams()))
                    .as("ledger LP " + position.getKey() + " + LP position").isEqualByComparingTo("0");
            eurOwed = eurOwed.add(position.getValue().eurOwed());
        }
        assertThat(lpBalance("EUR")).as("ledger LP EUR vs EUR the LP says it is owed").isEqualByComparingTo(eurOwed);
        // 6. No funds stay held for an order that is over.
        Set<String> finalOrders = ids("trading", "SELECT id FROM orders WHERE status IN ('FILLED', 'REJECTED')");
        Set<String> held = ids("ledger", "SELECT order_id FROM holds WHERE status = 'HELD'");
        held.retainAll(finalOrders);
        assertThat(held).as("holds still HELD for final orders").isEmpty();
    }

    /** Orders currently in flight in trading-service. */
    static int nonFinalOrders() {
        return count("trading", "SELECT count(*) FROM orders WHERE status NOT IN ('FILLED', 'REJECTED')");
    }

    /** Ids of the orders currently in flight in trading-service. */
    static Set<String> nonFinalOrderIds() {
        return ids("trading", "SELECT id FROM orders WHERE status NOT IN ('FILLED', 'REJECTED')");
    }

    static BigDecimal balance(String owner, String asset) {
        return decimal("ledger", "SELECT balance FROM accounts WHERE owner_id = '" + owner + "' AND asset = '"
                + asset + "'");
    }

    private static BigDecimal lpBalance(String asset) {
        return balance("LP", asset);
    }

    private static int count(String database, String sql) {
        return decimal(database, sql).intValue();
    }

    private static BigDecimal decimal(String database, String sql) {
        try (Connection connection = connect(database); Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getBigDecimal(1);
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }

    private static Set<String> ids(String database, String sql) {
        Set<String> ids = new HashSet<>();
        try (Connection connection = connect(database); Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
            return ids;
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }

    private static Connection connect(String database) throws SQLException {
        return DriverManager.getConnection("jdbc:postgresql://localhost:5432/" + database, database, database);
    }
}
