package io.github.mojtaba98mz.bullion.sim.lp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

/**
 * Orders are idempotent by the client's reference: asking again for the same {@code clientRef} returns the order as
 * first recorded — checked before anything else, so even a late duplicate of a filled order answers {@code FILLED}.
 *
 * <p>A new order processed after its {@code validUntil} is rejected as {@code EXPIRED}. That is what lets the platform
 * treat "never seen" as final once the validity has passed: nothing can fill afterwards.
 */
@Component
class FillBook {

    record Position(String metal, BigDecimal grams, BigDecimal eurOwed) {
    }

    private static final double MAX_SLIPPAGE = 0.001;

    private final Map<String, BigDecimal> basePricePerGram;
    private final Clock clock;
    private final Map<UUID, LpOrder> orders = new ConcurrentHashMap<>();
    private final AtomicInteger rejectNext = new AtomicInteger();

    FillBook(LiquidityProviderSimulatorApplication.LpProperties properties, Clock clock) {
        this.basePricePerGram = Map.copyOf(properties.basePricePerGram());
        this.clock = clock;
    }

    boolean trades(String metal) {
        return basePricePerGram.containsKey(metal);
    }

    LpOrder place(UUID clientRef, String metal, String side, BigDecimal grams, Instant validUntil) {
        return orders.computeIfAbsent(clientRef, ref -> {
            if (clock.instant().isAfter(validUntil)) {
                return new LpOrder(ref, metal, side, grams, "REJECTED", "EXPIRED", null, null);
            }
            if (rejectNext.getAndUpdate(n -> Math.max(n - 1, 0)) > 0) {
                return new LpOrder(ref, metal, side, grams, "REJECTED", "SCRIPTED", null, null);
            }
            return new LpOrder(ref, metal, side, grams, "FILLED", null, UUID.randomUUID(),
                    priceWithSlippage(basePricePerGram.get(metal)));
        });
    }

    Optional<LpOrder> find(UUID clientRef) {
        return Optional.ofNullable(orders.get(clientRef));
    }

    /** Net grams the house bought, and net EUR it owes, per metal; each fill's cost rounded to cents. */
    List<Position> positions() {
        return basePricePerGram.keySet().stream().sorted().map(metal -> {
            BigDecimal grams = BigDecimal.ZERO.setScale(4);
            BigDecimal eur = BigDecimal.ZERO.setScale(2);
            for (LpOrder order : orders.values()) {
                if (!order.filled() || !order.metal().equals(metal)) {
                    continue;
                }
                BigDecimal cost = order.pricePerGram().multiply(order.grams()).setScale(2, RoundingMode.HALF_UP);
                boolean buy = "BUY".equals(order.side());
                grams = buy ? grams.add(order.grams()) : grams.subtract(order.grams());
                eur = buy ? eur.add(cost) : eur.subtract(cost);
            }
            return new Position(metal, grams.setScale(4, RoundingMode.HALF_UP), eur);
        }).toList();
    }

    void rejectNext(int count) {
        rejectNext.set(count);
    }

    private static BigDecimal priceWithSlippage(BigDecimal base) {
        double slippage = ThreadLocalRandom.current().nextDouble(-MAX_SLIPPAGE, MAX_SLIPPAGE);
        return base.multiply(BigDecimal.valueOf(1 + slippage)).setScale(2, RoundingMode.HALF_UP);
    }
}
