package io.github.mojtaba98mz.bullion.sim.lp;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class HedgeOrderController {

    record HedgeOrder(@NotNull UUID clientRef,
                      @NotNull String metal,
                      @NotNull @Pattern(regexp = "BUY|SELL") String side,
                      @NotNull @Positive @Digits(integer = 14, fraction = 4) BigDecimal grams) {
    }

    private final FillBook book;

    HedgeOrderController(FillBook book) {
        this.book = book;
    }

    @PostMapping("/v1/orders")
    FillBook.Fill place(@Valid @RequestBody HedgeOrder order) {
        if (!book.trades(order.metal())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown metal " + order.metal());
        }
        return book.fill(order.clientRef(), order.metal(), order.side(), order.grams());
    }
}
