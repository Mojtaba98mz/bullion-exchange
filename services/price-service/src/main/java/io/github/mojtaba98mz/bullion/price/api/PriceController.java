package io.github.mojtaba98mz.bullion.price.api;

import io.github.mojtaba98mz.bullion.price.price.Metal;
import io.github.mojtaba98mz.bullion.price.price.PriceService;
import io.github.mojtaba98mz.bullion.price.price.PriceUnavailableException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/prices")
public class PriceController {

    private final PriceService prices;

    public PriceController(PriceService prices) {
        this.prices = prices;
    }

    /**
     * Latest spot price. {@code stale: true} means every provider is currently failing and this is the last known
     * price, still within the configured staleness limit; clients that must not trade on old prices should check it.
     */
    @GetMapping("/{metal}")
    public PriceResponse latest(@PathVariable Metal metal) {
        return PriceResponse.from(prices.latest(metal));
    }

    @ExceptionHandler(PriceUnavailableException.class)
    ProblemDetail unavailable(PriceUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }
}
