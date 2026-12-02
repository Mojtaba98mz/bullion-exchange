package io.github.mojtaba98mz.bullion.trading.api;

import io.github.mojtaba98mz.bullion.trading.order.IdempotencyKeyReuseException;
import io.github.mojtaba98mz.bullion.trading.order.QuoteAlreadyOrderedException;
import io.github.mojtaba98mz.bullion.trading.order.QuoteExpiredException;
import io.github.mojtaba98mz.bullion.trading.order.QuoteNotFoundException;
import io.github.mojtaba98mz.bullion.trading.quote.InvalidQuoteRequestException;
import io.github.mojtaba98mz.bullion.trading.quote.PriceUnavailableException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Domain exceptions as RFC 9457 problem details. */
@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(PriceUnavailableException.class)
    ProblemDetail priceUnavailable(PriceUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(InvalidQuoteRequestException.class)
    ProblemDetail invalidQuote(InvalidQuoteRequestException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** Also for another customer's quote: indistinguishable from a missing one. */
    @ExceptionHandler(QuoteNotFoundException.class)
    ProblemDetail quoteNotFound(QuoteNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({QuoteExpiredException.class, QuoteAlreadyOrderedException.class})
    ProblemDetail quoteConflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyReuseException.class)
    ProblemDetail keyReuse(IdempotencyKeyReuseException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }
}
