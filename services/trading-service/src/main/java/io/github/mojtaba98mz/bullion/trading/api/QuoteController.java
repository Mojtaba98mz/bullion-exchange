package io.github.mojtaba98mz.bullion.trading.api;

import io.github.mojtaba98mz.bullion.trading.quote.QuoteService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class QuoteController {

    private final QuoteService quotes;

    QuoteController(QuoteService quotes) {
        this.quotes = quotes;
    }

    @PostMapping("/api/v1/customers/{customerId}/quotes")
    @ResponseStatus(HttpStatus.CREATED)
    QuoteResponse create(@PathVariable String customerId, @Valid @RequestBody CreateQuoteRequest request) {
        return QuoteResponse.from(quotes.create(customerId, request.metal(), request.side(), request.grams()));
    }
}
