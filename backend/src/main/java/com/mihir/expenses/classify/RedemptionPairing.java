package com.mihir.expenses.classify;

import com.mihir.expenses.cards.CardCoverage;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Pairs redemptions with the investment entries they repay. The principal part of a redemption is money coming back;
 * whatever it brings on top is a return. An unpaired redemption counts wholly as redeemed, with no return.
 */
public final class RedemptionPairing {
    private RedemptionPairing() {}

    private static final String PAIRED_PRINCIPAL = "(SELECT SUM(vp.principal_paise) FROM valid_redemption_pairs vp WHERE vp.redemption_txn_id = t.id)";

    /** True when row {@code t} repays an investment made after it: the money came first, so none of it is a return. */
    private static final String ADVANCE = "EXISTS (SELECT 1 FROM valid_redemption_pairs va JOIN transactions ve ON ve.id = va.investment_txn_id " +
        "WHERE va.redemption_txn_id = t.id AND ve.txn_date > t.txn_date)";

    /** Paise of redemption row {@code t} that is not a return (the whole amount while unpaired, or when it came first). */
    public static final String PRINCIPAL = "(CASE WHEN " + ADVANCE + " THEN t.amount_paise ELSE COALESCE(" + PAIRED_PRINCIPAL + ", t.amount_paise) END)";
    /** Paise of redemption row {@code t} earned on top of the principal (0 while unpaired, negative on a loss). */
    public static final String GAIN = "(t.amount_paise - " + PRINCIPAL + ")";
    /** What row {@code t} adds to returns: all of an income / interest row, only the gain of a redemption. */
    public static final String RETURN_AMOUNT = "CASE WHEN t.txn_type = 'investment_redemption' THEN " + GAIN + " ELSE t.amount_paise END";

    /** Holdings whose redemptions are paired: not family money, and not PPF (its statement already separates interest). */
    public static final String ELIGIBLE = "i.kind NOT IN ('ppf','family') AND NOT EXISTS (SELECT 1 FROM ppf_entries x WHERE x.investment_id = i.id)";

    /** An investment entry (txnId null = the holding's opening balance) and the principal not yet repaid. */
    public record Entry(Long txnId, String date, long amountPaise, long remainingPaise, String description) {}

    /** Entries of a holding, oldest first. Pairs of {@code exceptRedemption} are ignored, so that it can be re-paired. */
    public static List<Entry> entries(JdbcClient jdbc, long holdingId, long exceptRedemption) {
        List<Entry> out = new ArrayList<>();
        jdbc.sql("""
                SELECT NULL AS txnId, i.opened_on AS date, i.opening_invested_paise AS amount,
                       i.opening_invested_paise - COALESCE((SELECT SUM(p.principal_paise) FROM valid_redemption_pairs p
                         WHERE p.investment_id = i.id AND p.investment_txn_id IS NULL AND p.redemption_txn_id <> :except), 0) AS remaining,
                       'Opening balance (invested before tracking began)' AS description
                FROM investments i WHERE i.id = :id AND i.opening_invested_paise > 0""")
                .param("id", holdingId).param("except", exceptRedemption).query().listOfRows().forEach(r -> out.add(entry(r)));
        jdbc.sql("""
                SELECT t.id AS txnId, t.txn_date AS date, t.amount_paise AS amount,
                       t.amount_paise - COALESCE((SELECT SUM(p.principal_paise) FROM valid_redemption_pairs p
                         WHERE p.investment_txn_id = t.id AND p.redemption_txn_id <> :except), 0) AS remaining,
                       COALESCE(t.counterparty_name, t.description, t.raw_description) AS description
                FROM transactions t WHERE t.investment_id = :id AND t.deleted_at IS NULL AND t.txn_type = 'investment' AND t.direction = 'debit'
                  AND """ + " " + CardCoverage.NOT_COVERED_DEBIT + " ORDER BY t.txn_date, t.id")
                .param("id", holdingId).param("except", exceptRedemption).query().listOfRows().forEach(r -> out.add(entry(r)));
        return out;
    }

    private static Entry entry(Map<String, Object> r) {
        Object id = r.get("txnId");
        return new Entry(id == null ? null : ((Number) id).longValue(), (String) r.get("date"), ((Number) r.get("amount")).longValue(),
                ((Number) r.get("remaining")).longValue(), (String) r.get("description"));
    }

    /** Whether the entry was made after the redemption, i.e. the money was received first. */
    public static boolean madeAfter(Entry e, String redemptionDate) {
        return e.txnId() != null && e.date() != null && e.date().compareTo(redemptionDate) > 0;
    }

    /**
     * Drops pairs that no longer hold, then pairs every undecided redemption that has exactly one earlier open entry.
     * With several open entries the user chooses. Idempotent.
     */
    public static void autoPair(JdbcClient jdbc, long userId) {
        String mine = "SELECT id FROM investments WHERE user_id = " + userId;   // userId is a long, not user input
        String broken = "SELECT redemption_txn_id FROM redemption_pairs WHERE investment_id IN (" + mine + ") " +
                        "AND redemption_txn_id NOT IN (SELECT redemption_txn_id FROM valid_redemption_pairs)";
        jdbc.sql("DELETE FROM redemption_manual WHERE redemption_txn_id IN (" + broken + ")").update();
        jdbc.sql("DELETE FROM redemption_pairs WHERE redemption_txn_id IN (" + broken + ")").update();

        List<Map<String, Object>> open = jdbc.sql(
                "SELECT t.id, t.txn_date AS date, t.amount_paise AS amount, t.investment_id AS holding FROM transactions t " +
                "JOIN investments i ON i.id = t.investment_id WHERE i.user_id = ? AND " + ELIGIBLE +
                " AND t.deleted_at IS NULL AND t.txn_type = 'investment_redemption' AND t.direction = 'credit' " +
                "AND t.id NOT IN (SELECT redemption_txn_id FROM redemption_pairs) " +
                "AND t.id NOT IN (SELECT redemption_txn_id FROM redemption_manual) ORDER BY t.txn_date, t.id")
                .param(userId).query().listOfRows();
        for (Map<String, Object> r : open) {
            long id = ((Number) r.get("id")).longValue(), holding = ((Number) r.get("holding")).longValue();
            List<Entry> c = entries(jdbc, holding, id).stream()
                    // automatically only with an earlier entry: repaying a later one is the user's call
                    .filter(e -> e.remainingPaise() > 0 && (e.date() == null || e.date().compareTo((String) r.get("date")) <= 0)).toList();
            if (c.size() == 1)
                insert(jdbc, id, holding, c.get(0).txnId(), Math.min(c.get(0).remainingPaise(), ((Number) r.get("amount")).longValue()), "auto");
        }
    }

    public static void insert(JdbcClient jdbc, long redemption, long holding, Long entryTxn, long principal, String method) {
        jdbc.sql("INSERT INTO redemption_pairs (redemption_txn_id, investment_id, investment_txn_id, principal_paise, method) VALUES (?, ?, ?, ?, ?)")
                .params(redemption, holding, entryTxn, principal, method).update();
    }
}
