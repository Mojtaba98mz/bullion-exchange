package io.github.mojtaba98mz.bullion.trading.hedge;

import java.math.BigDecimal;

import io.github.mojtaba98mz.bullion.trading.order.RejectReason;

/** What an answer from the LP means for the order. */
public sealed interface HedgeOutcome {

    /** The LP filled exactly this order. */
    record Filled(String fillId, BigDecimal pricePerGram) implements HedgeOutcome {
    }

    /** The LP definitively refused it; it will never fill. */
    record Rejected(RejectReason reason) implements HedgeOutcome {
    }

    /** No usable answer: it may or may not have filled. Never a reason to release funds. */
    record Unknown(String cause) implements HedgeOutcome {
    }

    /** A lookup found no such order at the LP. */
    record NotFound() implements HedgeOutcome {
    }
}
