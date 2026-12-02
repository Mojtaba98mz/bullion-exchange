package io.github.mojtaba98mz.bullion.sim.lp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Component;

/**
 * Orders are idempotent by the client's reference: asking again for the same {@code clientRef} returns the original
 * fill instead of trading twice. That is what lets the platform retry a hedge after a timeout safely.
 */
@Component
class FillBook {

    record Fill(UUID fillId, UUID clientRef, String metal, String side, BigDecimal grams, BigDecimal pricePerGram,
                String status) {
    }

    private static final double MAX_SLIPPAGE = 0.001;

    private final Map<String, BigDecimal> basePricePerGram;
    private final Map<UUID, Fill> fills = new ConcurrentHashMap<>();

    FillBook(LiquidityProviderSimulatorApplication.LpProperties properties) {
        this.basePricePerGram = Map.copyOf(properties.basePricePerGram());
    }

    boolean trades(String metal) {
        return basePricePerGram.containsKey(metal);
    }

    Fill fill(UUID clientRef, String metal, String side, BigDecimal grams) {
        return fills.computeIfAbsent(clientRef, ref -> new Fill(UUID.randomUUID(), ref, metal, side, grams,
                priceWithSlippage(basePricePerGram.get(metal)), "FILLED"));
    }

    private static BigDecimal priceWithSlippage(BigDecimal base) {
        double slippage = ThreadLocalRandom.current().nextDouble(-MAX_SLIPPAGE, MAX_SLIPPAGE);
        return base.multiply(BigDecimal.valueOf(1 + slippage)).setScale(2, RoundingMode.HALF_UP);
    }
}
