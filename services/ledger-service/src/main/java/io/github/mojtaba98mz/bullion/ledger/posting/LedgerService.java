package io.github.mojtaba98mz.bullion.ledger.posting;

import static io.github.mojtaba98mz.bullion.ledger.account.AccountRepository.HOUSE;
import static io.github.mojtaba98mz.bullion.ledger.account.Asset.EUR;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.account.AccountRepository;
import io.github.mojtaba98mz.bullion.ledger.hold.Hold;
import io.github.mojtaba98mz.bullion.ledger.hold.HoldRepository;
import io.github.mojtaba98mz.bullion.ledger.messages.BookTrade;
import io.github.mojtaba98mz.bullion.ledger.messages.FundsReserved;
import io.github.mojtaba98mz.bullion.ledger.messages.ReservationRejected;
import io.github.mojtaba98mz.bullion.ledger.messages.ReserveFunds;
import io.github.mojtaba98mz.bullion.ledger.messages.ReserveFundsReply;
import io.github.mojtaba98mz.bullion.ledger.messages.TradeBooked;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every method runs in one database transaction: postings, balance updates, holds and (in the caller) the outbox
 * reply either all commit or none do.
 */
@Service
public class LedgerService {

    private final AccountRepository accounts;
    private final HoldRepository holds;
    private final JdbcClient jdbc;

    public LedgerService(AccountRepository accounts, HoldRepository holds, JdbcClient jdbc) {
        this.accounts = accounts;
        this.holds = holds;
        this.jdbc = jdbc;
    }

    /** Credits a deposit once per {@code reference}; a repeat returns the original transaction. */
    @Transactional
    public DepositResult deposit(String customerId, BigDecimal amountEur, String reference) {
        accounts.ensureCustomerAccounts(customerId);
        LedgerTransaction tx = new LedgerTransaction(TransactionType.DEPOSIT, "deposit:" + reference)
                .post(accounts.id(customerId, EUR), EUR, amountEur)
                .post(accounts.id(HOUSE, EUR), EUR, amountEur.negate());
        if (!claimReference(tx)) {
            return new DepositResult(existingTransaction(tx.reference()), false);
        }
        apply(tx);
        return new DepositResult(tx.id(), true);
    }

    @Transactional
    public ReserveFundsReply reserve(ReserveFunds command) {
        accounts.ensureCustomerAccounts(command.customerId());
        UUID account = accounts.id(command.customerId(), EUR);
        if (!accounts.reserve(account, command.amount())) {
            return new ReservationRejected(command.orderId(), "INSUFFICIENT_FUNDS");
        }
        return new FundsReserved(command.orderId(), holds.insert(command.orderId(), account, command.amount()));
    }

    /**
     * Captures the order's hold and books the buy: customer pays EUR to the house and receives metal from it.
     * The customer's EUR leg moves only the balance — its available part was taken when the funds were reserved.
     */
    @Transactional
    public TradeBooked bookTrade(BookTrade command) {
        Hold hold = holds.capture(command.orderId())
                .orElseThrow(() -> new IllegalStateException("No held funds for order " + command.orderId()));
        if (hold.amount().compareTo(command.amountEur()) != 0) {
            throw new IllegalStateException("Order " + command.orderId() + " books " + command.amountEur()
                    + " EUR but holds " + hold.amount());
        }
        BigDecimal eur = command.amountEur();
        BigDecimal grams = command.grams();
        LedgerTransaction tx = new LedgerTransaction(TransactionType.BUY, "order:" + command.orderId())
                .post(hold.accountId(), EUR, eur.negate(), BigDecimal.ZERO)
                .post(accounts.id(HOUSE, EUR), EUR, eur)
                .post(accounts.id(HOUSE, command.metal()), command.metal(), grams.negate())
                .post(accounts.id(command.customerId(), command.metal()), command.metal(), grams);
        if (!claimReference(tx)) {
            throw new IllegalStateException("Order " + command.orderId() + " was already booked");
        }
        apply(tx);
        return new TradeBooked(command.orderId(), tx.id());
    }

    /** Inserts the transaction header. {@code false} if its reference was already booked. */
    private boolean claimReference(LedgerTransaction tx) {
        tx.assertBalanced();
        return jdbc.sql("""
                        INSERT INTO ledger_transactions (id, type, reference)
                        VALUES (:id, :type, :reference)
                        ON CONFLICT (reference) DO NOTHING
                        """)
                .param("id", tx.id())
                .param("type", tx.type().name())
                .param("reference", tx.reference())
                .update() == 1;
    }

    private UUID existingTransaction(String reference) {
        return jdbc.sql("SELECT id FROM ledger_transactions WHERE reference = :reference")
                .param("reference", reference)
                .query(UUID.class)
                .single();
    }

    /**
     * Writes the postings and moves the balances. Accounts are locked in one global order (by id), so two
     * transactions touching the same accounts can never wait on each other in a cycle.
     */
    private void apply(LedgerTransaction tx) {
        tx.postings().stream()
                .sorted(Comparator.comparing(LedgerTransaction.Posting::accountId))
                .forEach(posting -> {
                    jdbc.sql("""
                                    INSERT INTO postings (id, transaction_id, account_id, asset, amount)
                                    VALUES (:id, :tx, :account, :asset, :amount)
                                    """)
                            .param("id", UUID.randomUUID())
                            .param("tx", tx.id())
                            .param("account", posting.accountId())
                            .param("asset", posting.asset().name())
                            .param("amount", posting.amount())
                            .update();
                    if (!accounts.applyDelta(posting.accountId(), posting.amount(), posting.availableDelta())) {
                        // Rolls back the whole transaction, postings included.
                        throw new IllegalStateException("Account " + posting.accountId() + " would go negative");
                    }
                });
    }
}
