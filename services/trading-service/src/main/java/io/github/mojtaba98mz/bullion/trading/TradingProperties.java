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
        LiquidityProvider liquidityProvider) {

    public record Topics(String prices, String ledgerCommands, String ledgerReplies, String events) {
    }

    public record LiquidityProvider(String baseUrl, Duration connectTimeout, Duration readTimeout) {
    }
}
