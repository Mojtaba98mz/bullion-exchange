package io.github.mojtaba98mz.bullion.trading.api;

import java.math.BigDecimal;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.order.Order;
import io.github.mojtaba98mz.bullion.trading.order.OrderStatus;
import io.github.mojtaba98mz.bullion.trading.order.RejectReason;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;

public record OrderResponse(UUID orderId, UUID quoteId, OrderStatus status, Metal metal, Side side,
                            BigDecimal grams, BigDecimal total, RejectReason rejectReason) {

    static OrderResponse from(Order order) {
        return new OrderResponse(order.id(), order.quoteId(), order.status(), order.metal(), order.side(),
                order.grams(), order.total(), order.rejectReason());
    }
}
