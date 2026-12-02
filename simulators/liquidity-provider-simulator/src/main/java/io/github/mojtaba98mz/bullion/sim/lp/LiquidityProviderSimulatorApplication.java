package io.github.mojtaba98mz.bullion.sim.lp;

import java.math.BigDecimal;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** A fake liquidity provider: the house's counterparty for hedging every customer trade. */
@SpringBootApplication
@EnableConfigurationProperties(LiquidityProviderSimulatorApplication.LpProperties.class)
public class LiquidityProviderSimulatorApplication {

    @ConfigurationProperties("sim.lp")
    record LpProperties(Map<String, BigDecimal> basePricePerGram) {
    }

    public static void main(String[] args) {
        SpringApplication.run(LiquidityProviderSimulatorApplication.class, args);
    }
}
