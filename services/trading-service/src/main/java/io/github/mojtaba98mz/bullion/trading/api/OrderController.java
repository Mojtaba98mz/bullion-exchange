package io.github.mojtaba98mz.bullion.trading.api;

import java.util.UUID;

import io.github.mojtaba98mz.bullion.trading.order.OrderService;
import io.github.mojtaba98mz.bullion.trading.order.PlacedOrder;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers/{customerId}/orders")
class OrderController {

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    /**
     * {@code 202 Accepted}: the order is placed and the trade is under way; poll it for the outcome.
     * {@code 200} with the same order for a repeat of the same Idempotency-Key.
     */
    @PostMapping
    ResponseEntity<OrderResponse> place(@PathVariable String customerId,
                                        @RequestHeader("Idempotency-Key") String idempotencyKey,
                                        @Valid @RequestBody PlaceOrderRequest request) {
        PlacedOrder placed = orders.place(customerId, request.quoteId(), idempotencyKey);
        return ResponseEntity.status(placed.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(OrderResponse.from(placed.order()));
    }

    @GetMapping("/{orderId}")
    ResponseEntity<OrderResponse> get(@PathVariable String customerId, @PathVariable UUID orderId) {
        return ResponseEntity.of(orders.find(customerId, orderId).map(OrderResponse::from));
    }
}
