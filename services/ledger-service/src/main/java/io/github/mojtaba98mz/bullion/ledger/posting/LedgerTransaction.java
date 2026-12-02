package io.github.mojtaba98mz.bullion.ledger.posting;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import io.github.mojtaba98mz.bullion.ledger.account.Asset;

/**
 * A set of postings that must sum to zero per asset: value moves between accounts, it is never created or
 * destroyed.
 *
 * <p>Each posting also says how much of the amount moves the account's <em>available</em> balance. Usually all of
 * it; when funds were already set aside by a hold, the available part was taken at reservation time.
 */
public class LedgerTransaction {

    public record Posting(UUID accountId, Asset asset, BigDecimal amount, BigDecimal availableDelta) {
    }

    private final UUID id = UUID.randomUUID();
    private final TransactionType type;
    private final String reference;
    private final List<Posting> postings = new ArrayList<>();

    public LedgerTransaction(TransactionType type, String reference) {
        this.type = type;
        this.reference = reference;
    }

    public LedgerTransaction post(UUID accountId, Asset asset, BigDecimal amount) {
        return post(accountId, asset, amount, amount);
    }

    /** A zero amount is skipped: a posting always moves something (e.g. a hedge cost that rounds to 0.00). */
    public LedgerTransaction post(UUID accountId, Asset asset, BigDecimal amount, BigDecimal availableDelta) {
        if (amount.signum() != 0) {
            postings.add(new Posting(accountId, asset, amount, availableDelta));
        }
        return this;
    }

    public void assertBalanced() {
        Map<Asset, BigDecimal> sums = postings.stream().collect(Collectors.groupingBy(Posting::asset,
                Collectors.reducing(BigDecimal.ZERO, Posting::amount, BigDecimal::add)));
        sums.forEach((asset, sum) -> {
            if (sum.signum() != 0) {
                throw new IllegalStateException("Transaction " + reference + " does not balance for " + asset);
            }
        });
    }

    public UUID id() {
        return id;
    }

    public TransactionType type() {
        return type;
    }

    public String reference() {
        return reference;
    }

    public List<Posting> postings() {
        return List.copyOf(postings);
    }
}
