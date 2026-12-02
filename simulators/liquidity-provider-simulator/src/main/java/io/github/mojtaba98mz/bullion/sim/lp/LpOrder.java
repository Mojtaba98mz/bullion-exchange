package io.github.mojtaba98mz.bullion.sim.lp;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * An order as the LP recorded it.
 *
 * @param status       {@code FILLED} or {@code REJECTED}
 * @param reason       why it was rejected ({@code EXPIRED}, {@code SCRIPTED}); null when filled
 * @param fillId       null when rejected
 * @param pricePerGram null when rejected
 */
record LpOrder(UUID clientRef, String metal, String side, BigDecimal grams, String status, String reason,
               UUID fillId, BigDecimal pricePerGram) {

    boolean filled() {
        return "FILLED".equals(status);
    }
}
