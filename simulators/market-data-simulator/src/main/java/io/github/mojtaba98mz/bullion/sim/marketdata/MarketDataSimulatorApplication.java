package io.github.mojtaba98mz.bullion.sim.marketdata;

import java.math.BigDecimal;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** A fake upstream spot-price API. Run two of them to give price-service a primary and a fallback. */
@SpringBootApplication
@EnableConfigurationProperties(MarketDataSimulatorApplication.SimProperties.class)
public class MarketDataSimulatorApplication {

    /** @param basePrices EUR per troy ounce, keyed by metal code */
    @ConfigurationProperties("sim")
    record SimProperties(String name, Map<String, BigDecimal> basePrices) {
    }

    public static void main(String[] args) {
        SpringApplication.run(MarketDataSimulatorApplication.class, args);
    }
}
