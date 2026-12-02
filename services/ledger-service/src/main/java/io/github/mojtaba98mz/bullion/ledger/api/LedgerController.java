package io.github.mojtaba98mz.bullion.ledger.api;

import java.util.List;

import io.github.mojtaba98mz.bullion.ledger.account.AccountRepository;
import io.github.mojtaba98mz.bullion.ledger.posting.DepositKeyReuseException;
import io.github.mojtaba98mz.bullion.ledger.posting.DepositResult;
import io.github.mojtaba98mz.bullion.ledger.posting.LedgerService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers/{customerId}")
class LedgerController {

    private final LedgerService ledger;
    private final AccountRepository accounts;

    LedgerController(LedgerService ledger, AccountRepository accounts) {
        this.ledger = ledger;
        this.accounts = accounts;
    }

    /**
     * Credits euros to a customer. Stand-in until payment-service (milestone 3) credits deposits from PSP webhooks.
     * {@code 201} the first time a key is seen, {@code 200} with the same transaction for a repeat, {@code 422} if
     * the customer reuses the key for a different amount.
     */
    @PostMapping("/deposits")
    ResponseEntity<DepositResponse> deposit(@PathVariable String customerId,
                                            @RequestHeader("Idempotency-Key") String idempotencyKey,
                                            @Valid @RequestBody DepositRequest request) {
        DepositResult result = ledger.deposit(customerId, request.amountEur(), idempotencyKey);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(new DepositResponse(result.transactionId()));
    }

    @GetMapping("/balances")
    List<BalanceResponse> balances(@PathVariable String customerId) {
        return accounts.balances(customerId).stream().map(BalanceResponse::from).toList();
    }

    @ExceptionHandler(DepositKeyReuseException.class)
    ProblemDetail keyReuse(DepositKeyReuseException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }
}
