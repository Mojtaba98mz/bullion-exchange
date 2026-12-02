package io.github.mojtaba98mz.bullion.ledger.posting;

import static io.github.mojtaba98mz.bullion.ledger.account.AccountRepository.HOUSE;
import static io.github.mojtaba98mz.bullion.ledger.account.AccountRepository.HOUSE_PNL;
import static io.github.mojtaba98mz.bullion.ledger.account.AccountRepository.LP;
import static io.github.mojtaba98mz.bullion.ledger.account.Asset.EUR;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;

import io.github.mojtaba98mz.bullion.ledger.account.AccountRepository;
import io.github.mojtaba98mz.bullion.ledger.account.Asset;
import io.github.mojtaba98mz.bullion.ledger.hold.Hold;
import io.github.mojtaba98mz.bullion.ledger.hold.HoldRepository;
import io.github.mojtaba98mz.bullion.ledger.hold.HoldStatus;
import io.github.mojtaba98mz.bullion.ledger.messages.BookTrade;
import io.github.mojtaba98mz.bullion.ledger.messages.FundsReleased;
import io.github.mojtaba98mz.bullion.ledger.messages.FundsReserved;
import io.github.mojtaba98mz.bullion.ledger.messages.ReleaseFunds;
import io.github.mojtaba98mz.bullion.ledger.messages.ReservationRejected;
import io.github.mojtaba98mz.bullion.ledger.messages.ReserveFunds;
import io.github.mojtaba98mz.bullion.ledger.messages.ReserveFundsReply;
import io.github.mojtaba98mz.bullion.ledger.messages.Side;
import io.github.mojtaba98mz.bullion.ledger.messages.TradeBooked;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every method runs in one database transaction: postings, balance updates, holds and (in the caller) the outbox
 * reply either all commit or none do.
 *
 * <p>Commands are idempotent by <em>order</em>, not only by message id: a command for an order that was already
 * reserved or booked — re-sent by a recovery job under a new message id, say — gets the original answer again
 * instead of an error.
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

    /**
     * Credits a deposit once per customer and {@code idempotencyKey}. A repeat with the same amount returns the
     * original transaction.
     *
     * @throws DepositKeyReuseException if the key was already used by this customer for a different amount
     */
    @Transactional
    public DepositResult deposit(String customerId, BigDecimal amountEur, String idempotencyKey) {
        accounts.ensureCustomerAccounts(customerId);
        UUID customerEur = accounts.id(customerId, EUR);
        LedgerTransaction tx = new LedgerTransaction(TransactionType.DEPOSIT,
                "deposit:" + customerId + ":" + idempotencyKey)
                .post(customerEur, EUR, amountEur)
                .post(accounts.id(HOUSE, EUR), EUR, amountEur.negate());
        if (!claimReference(tx)) {
            UUID existing = existingTransaction(tx.reference()).orElseThrow();
            if (postedAmount(existing, customerEur).compareTo(amountEur) != 0) {
                throw new DepositKeyReuseException(idempotencyKey);
            }
            return new DepositResult(existing, false);
        }
        apply(tx);
        return new DepositResult(tx.id(), true);
    }

    /**
     * Sets funds aside for an order. The outcome is stored per order — a hold, or a rejection — and a repeat of the
     * command answers from it, whatever the customer's balance is by then.
     */
    @Transactional
    public ReserveFundsReply reserve(ReserveFunds command) {
        Optional<Hold> existing = holds.findByOrder(command.orderId());
        if (existing.isPresent()) {
            return existing.get().status() == HoldStatus.REJECTED
                    ? new ReservationRejected(command.orderId(), "INSUFFICIENT_FUNDS")
                    : new FundsReserved(command.orderId(), existing.get().id());
        }
        accounts.ensureCustomerAccounts(command.customerId());
        UUID account = accounts.id(command.customerId(), command.asset());
        if (!accounts.reserve(account, command.amount())) {
            holds.insert(command.orderId(), account, command.amount(), HoldStatus.REJECTED);
            return new ReservationRejected(command.orderId(), "INSUFFICIENT_FUNDS");
        }
        return new FundsReserved(command.orderId(),
                holds.insert(command.orderId(), account, command.amount(), HoldStatus.HELD));
    }

    /**
     * Gives held funds back. Idempotent: an already released or rejected hold, or none at all, also answers
     * {@link FundsReleased}.
     *
     * @throws IllegalStateException if the order's hold was captured — releasing a booked trade is a saga bug
     */
    @Transactional
    public FundsReleased release(ReleaseFunds command) {
        Optional<Hold> released = holds.release(command.orderId());
        if (released.isPresent()) {
            Hold hold = released.get();
            if (!accounts.applyDelta(hold.accountId(), BigDecimal.ZERO, hold.amount())) {
                throw new IllegalStateException("Could not restore the hold of order " + command.orderId());
            }
        } else if (holds.findByOrder(command.orderId()).map(Hold::status).orElse(null) == HoldStatus.CAPTURED) {
            throw new IllegalStateException("Order " + command.orderId() + " is booked; its funds cannot be released");
        }
        return new FundsReleased(command.orderId());
    }

    /**
     * Captures the order's hold and books the hedged trade against the LP. With quote total {@code T}, grams {@code g}
     * and hedge cost {@code C = round(hedgePrice × g, 2)}:
     *
     * <pre>
     *                    BUY            SELL
     *   customer EUR     −T (balance)   +T
     *   LP EUR           +C             −C
     *   house P&L EUR    +(T − C)       +(C − T)     omitted when zero
     *   customer metal   +g             −g (balance)
     *   LP metal         −g             +g
     * </pre>
     *
     * The customer leg the hold already took from {@code available} moves only the balance.
     */
    @Transactional
    public TradeBooked bookTrade(BookTrade command) {
        Optional<UUID> booked = existingTransaction("order:" + command.orderId());
        if (booked.isPresent()) {
            return new TradeBooked(command.orderId(), booked.get());
        }
        boolean buy = command.side() == Side.BUY;
        Asset metal = command.metal();
        UUID customerEur = accounts.id(command.customerId(), EUR);
        UUID customerMetal = accounts.id(command.customerId(), metal);
        Hold hold = holds.capture(command.orderId())
                .orElseThrow(() -> new IllegalStateException("No held funds for order " + command.orderId()));
        UUID expectedAccount = buy ? customerEur : customerMetal;
        BigDecimal expectedAmount = buy ? command.amountEur() : command.grams();
        if (!hold.accountId().equals(expectedAccount) || hold.amount().compareTo(expectedAmount) != 0) {
            throw new IllegalStateException("Order " + command.orderId() + " books " + expectedAmount
                    + " but holds " + hold.amount() + " on another or the same account");
        }

        BigDecimal total = command.amountEur();
        BigDecimal grams = command.grams();
        BigDecimal cost = command.hedgePricePerGram().multiply(grams).setScale(2, RoundingMode.HALF_UP);
        BigDecimal pnl = buy ? total.subtract(cost) : cost.subtract(total);
        UUID lpEur = accounts.id(LP, EUR);
        UUID lpMetal = accounts.id(LP, metal);

        LedgerTransaction tx = new LedgerTransaction(buy ? TransactionType.BUY : TransactionType.SELL,
                "order:" + command.orderId());
        if (buy) {
            tx.post(customerEur, EUR, total.negate(), BigDecimal.ZERO)
                    .post(lpEur, EUR, cost)
                    .post(customerMetal, metal, grams)
                    .post(lpMetal, metal, grams.negate());
        } else {
            tx.post(customerMetal, metal, grams.negate(), BigDecimal.ZERO)
                    .post(lpMetal, metal, grams)
                    .post(lpEur, EUR, cost.negate())
                    .post(customerEur, EUR, total);
        }
        if (pnl.signum() != 0) {
            tx.post(accounts.id(HOUSE_PNL, EUR), EUR, pnl);
        }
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

    private Optional<UUID> existingTransaction(String reference) {
        return jdbc.sql("SELECT id FROM ledger_transactions WHERE reference = :reference")
                .param("reference", reference)
                .query(UUID.class)
                .optional();
    }

    private BigDecimal postedAmount(UUID transactionId, UUID accountId) {
        return jdbc.sql("SELECT amount FROM postings WHERE transaction_id = :tx AND account_id = :account")
                .param("tx", transactionId)
                .param("account", accountId)
                .query(BigDecimal.class)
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
