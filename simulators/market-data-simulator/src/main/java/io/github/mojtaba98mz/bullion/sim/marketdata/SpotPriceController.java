package io.github.mojtaba98mz.bullion.sim.marketdata;

import java.math.BigDecimal;
import java.time.Instant;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class SpotPriceController {

    record SpotPrice(String metal, BigDecimal price, String currency, Instant timestamp) {
    }

    private final RandomWalkPrices prices;

    SpotPriceController(RandomWalkPrices prices) {
        this.prices = prices;
    }

    /** Price per troy ounce in EUR. */
    @GetMapping("/v1/spot/{metal}")
    SpotPrice spot(@PathVariable String metal) {
        return prices.next(metal)
                .map(price -> new SpotPrice(metal, price, "EUR", Instant.now()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown metal " + metal));
    }
}
