package com.mihir.expenses.investments;

import com.mihir.expenses.classify.RedemptionPairing;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

/** Pairing redemptions with investment entries by hand. */
@Service
public class RedemptionService {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    public RedemptionService(JdbcClient jdbc, TransactionTemplate tx) { this.jdbc = jdbc; this.tx = tx; }

    /** One pairing of a redemption with an investment entry; investmentTxnId is null for the opening balance. */
    public record Pair(Long investmentTxnId, long principalPaise, String method, String txnDate) {}

    /** A redemption and what it is paired to. principalPaise and returnsPaise are null while it is unpaired. */
    public record Redemption(long id, String txnDate, long amountPaise, long investmentId, String description,
                             List<Pair> pairs, boolean paired, Long principalPaise, Long returnsPaise) {}

    /** The detail view adds the entries the redemption could still repay (serialised flat). */
    public record RedemptionDetail(@JsonUnwrapped Redemption redemption, List<RedemptionPairing.Entry> entries) {}

    public record PairItem(Long investmentTxnId, Object principal) {}
    /** Request body of the pairing call. */
    public record PairRequest(List<PairItem> pairs) {}

    private record Row(long id, String txnDate, long amountPaise, long investmentId, String description) {}

    private static final String SELECT =
        "SELECT t.id, t.txn_date AS txnDate, t.amount_paise AS amountPaise, t.investment_id AS investmentId, " +
        "COALESCE(t.counterparty_name, t.description, t.raw_description) AS description " +
        "FROM transactions t JOIN investments i ON i.id = t.investment_id " +
        "WHERE t.deleted_at IS NULL AND t.txn_type = 'investment_redemption' AND t.direction = 'credit' AND " + RedemptionPairing.ELIGIBLE +
        " AND i.user_id = :uid";

    /** Redemptions of a holding with what each is paired to. Empty for PPF and family holdings. */
    public List<Redemption> list(long userId, long id) {
        return jdbc.sql(SELECT + " AND i.id = :id ORDER BY t.txn_date DESC, t.id DESC").param("uid", userId).param("id", id)
                .query(Row.class).list().stream().map(this::withPairs).toList();
    }

    /** One redemption, its pairs, and the entries it could repay. */
    public RedemptionDetail get(long userId, long txnId) {
        Redemption r = withPairs(redemption(userId, txnId));
        return new RedemptionDetail(r, RedemptionPairing.entries(jdbc, r.investmentId(), txnId).stream()
                .filter(e -> e.remainingPaise() > 0).toList());
    }

    /**
     * Replace the pairs of a redemption: {"pairs": [{"investmentTxnId": 12 | null (opening balance), "principal": "50000"}]}.
     * Principal above the redemption amount records a loss. An empty list leaves it unpaired.
     */
    public RedemptionDetail pair(long userId, long txnId, PairRequest body) {
        if (body == null || body.pairs() == null) throw new IllegalArgumentException("pairs is required");
        tx.executeWithoutResult(s -> {
            Row r = redemption(userId, txnId);
            long holding = r.investmentId();
            jdbc.sql("DELETE FROM redemption_pairs WHERE redemption_txn_id = ?").param(txnId).update();
            jdbc.sql("INSERT OR IGNORE INTO redemption_manual (redemption_txn_id) VALUES (?)").param(txnId).update();
            Map<Long, RedemptionPairing.Entry> open = new HashMap<>();
            for (RedemptionPairing.Entry e : RedemptionPairing.entries(jdbc, holding, txnId))
                if (e.remainingPaise() > 0) open.put(e.txnId(), e);
            Set<Long> seen = new HashSet<>();
            long total = 0;
            boolean advance = false;
            for (PairItem p : body.pairs()) {
                Long entry = p.investmentTxnId();
                RedemptionPairing.Entry e = open.get(entry);
                if (e == null) throw new ImportException(422, "That investment entry is not open for this redemption");
                if (!seen.add(entry)) throw new ImportException(422, "An investment entry is listed twice");
                Long principal = Money.parse(p.principal() == null ? null : String.valueOf(p.principal()));
                if (principal == null || principal <= 0 || principal > e.remainingPaise())
                    throw new ImportException(422, "Principal must be more than zero and no more than what is still invested in the entry");
                RedemptionPairing.insert(jdbc, txnId, holding, entry, principal, "manual");
                total += principal;
                advance |= RedemptionPairing.madeAfter(e, r.txnDate());
            }
            if (advance && total > r.amountPaise())
                throw new ImportException(422, "Money received before an investment cannot repay more than the amount received");
        });
        return get(userId, txnId);
    }

    /** Forget the choice made by hand and pair automatically again. */
    public RedemptionDetail automatic(long userId, long txnId) {
        tx.executeWithoutResult(s -> {
            redemption(userId, txnId);
            jdbc.sql("DELETE FROM redemption_pairs WHERE redemption_txn_id = ?").param(txnId).update();
            jdbc.sql("DELETE FROM redemption_manual WHERE redemption_txn_id = ?").param(txnId).update();
            RedemptionPairing.autoPair(jdbc, userId);
        });
        return get(userId, txnId);
    }

    private Row redemption(long userId, long txnId) {
        return jdbc.sql(SELECT + " AND t.id = :id").param("uid", userId).param("id", txnId).query(Row.class).list().stream().findFirst()
                .orElseThrow(() -> new ImportException(404, "No redemption with that ID can be paired"));
    }

    private Redemption withPairs(Row row) {
        List<Pair> pairs = jdbc.sql("SELECT p.investment_txn_id AS investmentTxnId, p.principal_paise AS principalPaise, p.method, " +
                "e.txn_date AS txnDate FROM valid_redemption_pairs p LEFT JOIN transactions e ON e.id = p.investment_txn_id " +
                "WHERE p.redemption_txn_id = ? ORDER BY e.txn_date, p.id").param(row.id()).query(Pair.class).list();
        long principal = pairs.stream().mapToLong(Pair::principalPaise).sum();
        boolean advance = pairs.stream().anyMatch(p -> p.txnDate() != null && p.txnDate().compareTo(row.txnDate()) > 0);
        return new Redemption(row.id(), row.txnDate(), row.amountPaise(), row.investmentId(), row.description(), pairs, !pairs.isEmpty(),
                pairs.isEmpty() ? null : principal, pairs.isEmpty() ? null : advance ? 0L : row.amountPaise() - principal);
    }
}
