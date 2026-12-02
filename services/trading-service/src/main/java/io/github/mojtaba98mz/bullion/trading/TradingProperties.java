package io.github.mojtaba98mz.bullion.trading;

import java.math.BigDecimal;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param spread        fraction added to (BUY) or taken off (SELL) the mid price
 * @param quoteValidity how long a customer has to accept a quote
 * @param maxPriceAge   the oldest tick a quote may be priced from
 * @param maxClockSkew  how far in the future a tick's timestamp may be before the tick is discarded
 * @param maxGrams      largest quantity one quote may cover
 */
@ConfigurationProperties("trading")
public record TradingProperties(
        BigDecimal spread,
        Duration quoteValidity,
        Duration maxPriceAge,
        Duration maxClockSkew,
        BigDecimal maxGrams,
        Topics topics,
        LiquidityProvider liquidityProvider,
        Hedge hedge,
        Recovery recovery) {

    public record Topics(String prices, String ledgerCommands, String ledgerReplies, String events) {
    }

    public record LiquidityProvider(String baseUrl, Duration connectTimeout, Duration readTimeout) {
    }

    /**
     * @param validity  how long after acceptance the LP may still fill an order's hedge
     * @param clockSkew how far the LP's clock may be behind ours: "not found" counts as final only once the LP was
     *                  asked more than this long after the validity ended
     */
    public record Hedge(Duration validity, Duration clockSkew) {
    }

    /**
     * @param enabled    run the recovery job on this instance
     * @param stuckAfter how long an order may sit in one state before the job picks it up
     * @param maxBackoff longest pause between attempts on one order
     * @param alertAfter non-final for longer than this counts as stuck in the metrics
     * @param batchSize  orders claimed per run
     */
    public record Recovery(boolean enabled, Duration stuckAfter, Duration maxBackoff, Duration alertAfter,
                           int batchSize) {
    }
}
