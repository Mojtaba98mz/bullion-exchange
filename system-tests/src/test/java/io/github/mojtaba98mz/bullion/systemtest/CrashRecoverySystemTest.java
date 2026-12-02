package io.github.mojtaba98mz.bullion.systemtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * trading-service is killed with SIGKILL while orders are in flight; every order still ends exactly once. LP answers
 * are slowed to 1.5 s (under the 2 s timeout, so hedges still succeed) to keep orders queued at the moment of the kill.
 */
class CrashRecoverySystemTest extends SystemTestSupport {

    @Test
    void killingTradingServiceMidSagaResumesEveryOrder() throws Exception {
        List<String> customers = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String customer = customer("crash" + i);
            PlatformClient.deposit(customer, "10000.00");
            customers.add(customer);
        }
        Map<UUID, String> orders = new ConcurrentHashMap<>();
        Faults.slowResponses(Duration.ofMillis(1500));
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<?>> placing = new ArrayList<>();
            for (String customer : customers) {
                placing.add(pool.submit(() -> {
                    for (int n = 0; n < 3; n++) {
                        orders.put(PlatformClient.buy(customer, "XAU", "1"), customer);
                    }
                }));
            }
            for (Future<?> future : placing) {
                future.get();
            }
        } finally {
            pool.shutdown();
        }
        assertThat(orders).hasSize(30);
        Set<String> inFlightAtKill = InvariantChecker.nonFinalOrderIds();
        assertThat(inFlightAtKill).as("orders in flight when trading-service is killed").hasSizeGreaterThanOrEqualTo(10);

        Stack.kill("trading-service");
        Faults.clear();
        Stack.start("trading-service");

        Map<String, BigDecimal> filledGrams = new ConcurrentHashMap<>();
        Map<String, BigDecimal> filledEur = new ConcurrentHashMap<>();
        int filled = 0;
        int lpFills = 0;
        int resumedAndFilled = 0;
        for (Map.Entry<UUID, String> entry : orders.entrySet()) {
            JsonNode order = PlatformClient.awaitFinal(entry.getValue(), entry.getKey(), Duration.ofSeconds(120));
            if ("FILLED".equals(order.path("status").asString())) {
                filled++;
                if (inFlightAtKill.contains(entry.getKey().toString())) {
                    resumedAndFilled++;
                }
                filledGrams.merge(entry.getValue(), new BigDecimal(order.path("grams").asString()), BigDecimal::add);
                filledEur.merge(entry.getValue(), new BigDecimal(order.path("total").asString()), BigDecimal::add);
            } else {
                assertThat(order.path("rejectReason").asString()).isEqualTo("HEDGE_EXPIRED");
            }
            if (LpAdmin.order(entry.getKey()).map(lp -> "FILLED".equals(lp.path("status").asString())).orElse(false)) {
                lpFills++;
            }
        }

        assertThat(lpFills).as("LP fills for these orders").isEqualTo(filled);
        System.out.printf("crash test: %d orders, %d in flight at the kill, %d filled, %d of those resumed and filled%n",
                orders.size(), inFlightAtKill.size(), filled, resumedAndFilled);
        assertThat(resumedAndFilled).as("orders in flight at the kill that the restarted service carried to FILLED")
                .isGreaterThanOrEqualTo(inFlightAtKill.size() / 3);
        for (String customer : customers) {
            Map<String, BigDecimal> balances = PlatformClient.balances(customer);
            assertThat(balances.get("XAU")).as(customer + " XAU")
                    .isEqualByComparingTo(filledGrams.getOrDefault(customer, BigDecimal.ZERO));
            assertThat(balances.get("EUR")).as(customer + " EUR")
                    .isEqualByComparingTo(new BigDecimal("10000.00")
                            .subtract(filledEur.getOrDefault(customer, BigDecimal.ZERO)));
        }
    }
}
