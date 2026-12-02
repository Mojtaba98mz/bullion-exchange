package io.github.mojtaba98mz.bullion.trading.messages;

import java.math.BigDecimal;

import io.github.mojtaba98mz.bullion.trading.order.Order;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

/**
 * The commands an order sends to ledger-service, built in one place so a re-send by the recovery job is identical to
 * the original.
 */
public final class Commands {

    private Commands() {
    }

    /** EUR (the quote total) for a buy; the metal (grams) for a sell. */
    public static ReserveFunds reserveFunds(Order order) {
        return order.side() == Side.BUY
                ? new ReserveFunds(order.id(), order.customerId(), "EUR", order.total())
                : new ReserveFunds(order.id(), order.customerId(), order.metal().name(), order.grams());
    }

    public static BookTrade bookTrade(Order order, BigDecimal hedgePricePerGram) {
        return new BookTrade(order.id(), order.customerId(), order.side(), order.metal(), order.grams(),
                order.total(), hedgePricePerGram);
    }

    public static ReleaseFunds releaseFunds(Order order) {
        return new ReleaseFunds(order.id(), order.customerId());
    }
}
