package io.github.mojtaba98mz.bullion.trading.quote;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.price.Metal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class QuoteRepository {

    private final JdbcClient jdbc;

    public QuoteRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Quote quote, Instant createdAt) {
        jdbc.sql("""
                        INSERT INTO quotes (id, customer_id, metal, side, grams, price_per_gram, total, expires_at,
                                            created_at)
                        VALUES (:id, :customerId, :metal, :side, :grams, :pricePerGram, :total, :expiresAt,
                                :createdAt)
                        """)
                .param("id", quote.id())
                .param("customerId", quote.customerId())
                .param("metal", quote.metal().name())
                .param("side", quote.side().name())
                .param("grams", quote.grams())
                .param("pricePerGram", quote.pricePerGram())
                .param("total", quote.total())
                .param("expiresAt", Timestamp.from(quote.expiresAt()))
                .param("createdAt", Timestamp.from(createdAt))
                .update();
    }

    public Optional<Quote> find(UUID id) {
        return jdbc.sql("SELECT * FROM quotes WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Quote(
                        rs.getObject("id", UUID.class),
                        rs.getString("customer_id"),
                        Metal.valueOf(rs.getString("metal")),
                        Side.valueOf(rs.getString("side")),
                        rs.getBigDecimal("grams"),
                        rs.getBigDecimal("price_per_gram"),
                        rs.getBigDecimal("total"),
                        rs.getTimestamp("expires_at").toInstant()))
                .optional();
    }
}
