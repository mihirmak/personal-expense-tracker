package com.mihir.expenses.classify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.importers.ImportException;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Pairs the two legs of self transfers. Idempotent and independent of the order statements were imported in: every run first drops the
 * automatic pairs and re-derives them from all rows now present, so a pair made when only part of the data was there (a debit with one
 * candidate credit, before a second candidate arrived) is judged again on the full set. Pairs made or removed by hand are never touched.
 * Rows the user linked or unlinked by hand carry "transferGroup" in user_overridden_fields and are left out of auto-pairing.
 */
@Component
public class TransferMatcher {
    private final JdbcClient jdbc;
    private final RuleEngine rules;
    private final ObjectMapper om;

    /** How far apart (in days) the two legs of a transfer may be dated: NEFT and weekend transfers can credit a day or two later. */
    static final int MAX_DAY_GAP = 3;

    public TransferMatcher(JdbcClient jdbc, RuleEngine rules, ObjectMapper om) {
        this.jdbc = jdbc;
        this.rules = rules;
        this.om = om;
    }

    private static final String NOT_USER_OVERRIDDEN =
            "(txn_type = 'self_transfer' OR " + Overrides.hasNot("", "txnType") + ")";

    private static String notHandLinked(String alias) {
        return Overrides.hasNot(alias, "transferGroup");
    }

    /** Only pairs / marks rows of one user's accounts: a payment from one user to another is not a self transfer. */
    public int run(long userId) {
        List<String> ownNames = ownNames(userId);
        Long cat = rules.categoryId("Self transfer");
        // 0) forget automatic pairs; hand links carry "transferGroup" in user_overridden_fields and stay
        jdbc.sql("UPDATE transactions SET transfer_group_id = NULL WHERE transfer_group_id IS NOT NULL AND " + notHandLinked("") + " " +
                 "AND account_id IN (SELECT id FROM accounts WHERE user_id = ?)").param(userId).update();
        // 1) exact: same UPI RRN, opposite directions, two different accounts, same amount
        List<Map<String, Object>> pairs = jdbc.sql(
                "SELECT d.id AS did, c.id AS cid FROM transactions d JOIN transactions c " +
                "ON c.upi_rrn = d.upi_rrn AND c.account_id <> d.account_id " +
                "WHERE d.direction = 'debit' AND c.direction = 'credit' AND d.amount_paise = c.amount_paise " +
                "AND d.upi_rrn IS NOT NULL AND d.transfer_group_id IS NULL AND c.transfer_group_id IS NULL " +
                "AND d.deleted_at IS NULL AND c.deleted_at IS NULL " +
                "AND d.account_id IN (SELECT id FROM accounts WHERE user_id = ?) AND c.account_id IN (SELECT id FROM accounts WHERE user_id = ?) " +
                "AND " + notHandLinked("d") + " AND " + notHandLinked("c") + " " +
                "AND (d.txn_type = 'self_transfer' OR " + Overrides.hasNot("d", "txnType") + ") " +
                "AND (c.txn_type = 'self_transfer' OR " + Overrides.hasNot("c", "txnType") + ") " +
                "ORDER BY d.id, c.id").params(userId, userId).query().listOfRows();
        Set<Object> taken = new HashSet<>();   // a row joins at most one pair, chosen by id, not by whatever order the database returned
        int exact = 0;
        for (Map<String, Object> p : pairs)
            if (!taken.contains(p.get("did")) && !taken.contains(p.get("cid"))) { taken.add(p.get("did")); taken.add(p.get("cid")); pair(p.get("did"), p.get("cid"), cat); exact++; }
        // 2) one leg only: own name in a UPI counterparty -> self transfer, "other side not yet imported"
        int single = 0;
        for (String n : ownNames)
            single += jdbc.sql(
                    "UPDATE transactions SET txn_type = 'self_transfer', " +
                    "category_id = CASE WHEN " + Overrides.hasNot("", "categoryId") + " THEN ? ELSE category_id END, " +
                    "needs_review = 0, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') " +
                    "WHERE source = 'bank_import' AND channel LIKE 'UPI%' AND transfer_group_id IS NULL " +
                    "AND txn_type <> 'self_transfer' AND deleted_at IS NULL AND upi_rrn IS NOT NULL " +
                    "AND account_id IN (SELECT id FROM accounts WHERE user_id = ?) " +
                    "AND upper(counterparty_name) LIKE upper(?) || '%' AND " + NOT_USER_OVERRIDDEN)
                    .params(cat, userId, n).update();
        // 3) both legs already marked self transfer (by hand or by own name) but the banks printed no common RRN
        //    (NEFT / IMPS / different refs): same amount, opposite directions, two of the user's accounts, a few days apart.
        //    Only unambiguous pairs are linked — a debit with exactly one such credit, and that credit with exactly one
        //    such debit. Anything else is left for "Link other side" in the transaction's detail panel.
        List<Map<String, Object>> loose = jdbc.sql(
                "SELECT d.id AS did, c.id AS cid FROM transactions d JOIN transactions c " +
                "ON c.account_id <> d.account_id AND c.amount_paise = d.amount_paise " +
                "AND abs(julianday(c.txn_date) - julianday(d.txn_date)) <= " + MAX_DAY_GAP + " " +
                "WHERE d.direction = 'debit' AND c.direction = 'credit' " +
                "AND d.txn_type = 'self_transfer' AND c.txn_type = 'self_transfer' " +
                "AND d.transfer_group_id IS NULL AND c.transfer_group_id IS NULL " +
                "AND d.deleted_at IS NULL AND c.deleted_at IS NULL " +
                "AND d.account_id IN (SELECT id FROM accounts WHERE user_id = ?) AND c.account_id IN (SELECT id FROM accounts WHERE user_id = ?) " +
                "AND " + notHandLinked("d") + " AND " + notHandLinked("c")).params(userId, userId).query().listOfRows();
        Map<Object, Integer> perDebit = new HashMap<>(), perCredit = new HashMap<>();
        for (Map<String, Object> p : loose) {
            perDebit.merge(p.get("did"), 1, Integer::sum);
            perCredit.merge(p.get("cid"), 1, Integer::sum);
        }
        int fuzzy = 0;
        for (Map<String, Object> p : loose)
            if (perDebit.get(p.get("did")) == 1 && perCredit.get(p.get("cid")) == 1) { pair(p.get("did"), p.get("cid"), cat); fuzzy++; }
        return (exact + fuzzy) * 2 + single;
    }

    private void pair(Object debitId, Object creditId, Long cat) {
        // derived from the two ids, so re-deriving the same pair gives the same group
        String group = UUID.nameUUIDFromBytes((debitId + ":" + creditId).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        for (Object id : new Object[] {debitId, creditId})
            jdbc.sql("UPDATE transactions SET transfer_group_id = ?, txn_type = 'self_transfer', " +
                     "category_id = CASE WHEN " + Overrides.hasNot("", "categoryId") + " THEN ? ELSE category_id END, " +
                     "needs_review = 0, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ? AND transfer_group_id IS NULL")
                    .params(group, cat, id).update();
    }

    // ---- by hand

    /** Rows of the other side that could be this transfer's other leg: same amount, opposite direction, another own account. */
    public List<Map<String, Object>> candidates(long userId, long id) {
        own(userId, id);
        return jdbc.sql(
                "SELECT c.id, c.txn_date AS txnDate, a.display_name AS account, c.amount_paise AS amountPaise, c.direction, " +
                "c.txn_type AS txnType, c.counterparty_name AS counterpartyName, c.raw_description AS rawDescription, c.channel, " +
                "CAST(abs(julianday(c.txn_date) - julianday(t.txn_date)) AS INTEGER) AS dayGap " +
                "FROM transactions t JOIN transactions c ON c.amount_paise = t.amount_paise AND c.direction <> t.direction " +
                "AND c.account_id <> t.account_id JOIN accounts a ON a.id = c.account_id " +
                "WHERE t.id = ? AND a.user_id = ? AND c.deleted_at IS NULL AND c.transfer_group_id IS NULL " +
                "AND abs(julianday(c.txn_date) - julianday(t.txn_date)) <= 10 " +
                "ORDER BY (c.txn_type = 'self_transfer') DESC, dayGap, c.id LIMIT 10").params(id, userId).query().listOfRows();
    }

    /** Link two rows as the two legs of one self transfer. Both become self_transfer; the link is kept through re-imports and rule runs. */
    public void link(long userId, long a, long b) {
        if (a == b) throw new ImportException(422, "Pick a different transaction for the other side.");
        Map<String, Object> x = own(userId, a), y = own(userId, b);
        if (Objects.equals(x.get("account_id"), y.get("account_id")))
            throw new ImportException(422, "Both rows are in the same account; the other side of a self transfer is in another account.");
        if (Objects.equals(x.get("direction"), y.get("direction")))
            throw new ImportException(422, "Both rows are money " + (x.get("direction").equals("debit") ? "out" : "in") + "; one side must be money out and the other money in.");
        if (!Objects.equals(((Number) x.get("amount_paise")).longValue(), ((Number) y.get("amount_paise")).longValue()))
            throw new ImportException(422, "The amounts differ, so these can't be the two sides of one transfer.");
        Object gx = x.get("transfer_group_id"), gy = y.get("transfer_group_id");
        if (gx != null && gx.equals(gy)) return;   // already linked to each other
        for (Map<String, Object> r : List.of(x, y))
            if (r.get("transfer_group_id") != null)
                throw new ImportException(422, "#" + r.get("id") + " is already linked to another transaction; unlink it first.");
        Long cat = rules.categoryId("Self transfer");
        String group = UUID.randomUUID().toString();
        for (Map<String, Object> r : List.of(x, y)) {
            long id = ((Number) r.get("id")).longValue();
            List<String> ov = overridden(r);
            String oldType = (String) r.get("txn_type");
            jdbc.sql("UPDATE transactions SET transfer_group_id = ?, txn_type = 'self_transfer', " +
                     "category_id = CASE WHEN " + Overrides.hasNot("", "categoryId") + " THEN ? ELSE category_id END, " +
                     "needs_review = 0, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?").params(group, cat, id).update();
            if (!"self_transfer".equals(oldType)) {
                edit(id, "txnType", oldType, "self_transfer");
                if (!ov.contains("txnType")) ov.add("txnType");
            }
            edit(id, "transferLink", null, "#" + (id == a ? b : a));
            if (!ov.contains("transferGroup")) ov.add("transferGroup");
            saveOverridden(id, ov);
        }
    }

    /** Undo a link (automatic or by hand). Both rows stay self transfers; auto-pairing won't link them again. */
    public void unlink(long userId, long id) {
        Object group = own(userId, id).get("transfer_group_id");
        if (group == null) return;
        List<Map<String, Object>> legs = jdbc.sql("SELECT id, user_overridden_fields FROM transactions WHERE transfer_group_id = ?").param(group).query().listOfRows();
        for (Map<String, Object> r : legs) {
            long rid = ((Number) r.get("id")).longValue();
            String peers = legs.stream().map(l -> l.get("id")).filter(o -> ((Number) o).longValue() != rid).map(o -> "#" + o).reduce((p, q) -> p + "," + q).orElse(null);
            List<String> ov = overridden(r);
            if (!ov.contains("transferGroup")) ov.add("transferGroup");
            jdbc.sql("UPDATE transactions SET transfer_group_id = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?").param(rid).update();
            edit(rid, "transferLink", peers, null);
            saveOverridden(rid, ov);
        }
    }

    private Map<String, Object> own(long userId, long id) {
        return jdbc.sql("SELECT t.id, t.account_id, t.direction, t.amount_paise, t.transfer_group_id, t.txn_type, t.user_overridden_fields " +
                        "FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND t.deleted_at IS NULL AND a.user_id = ?")
                .params(id, userId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ImportException(404, "Transaction #" + id + " not found"));
    }

    private void edit(long id, String field, String oldValue, String newValue) {
        jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, ?, ?, ?)")
                .params(id, field, oldValue, newValue).update();
    }

    private List<String> overridden(Map<String, Object> r) {
        return Overrides.parse((String) r.get("user_overridden_fields"));
    }

    private void saveOverridden(long id, List<String> ov) {
        jdbc.sql("UPDATE transactions SET user_overridden_fields = ? WHERE id = ?").params(Overrides.toJson(ov), id).update();
    }

    private List<String> ownNames(long userId) {
        String s = jdbc.sql("SELECT own_names FROM users WHERE id = ?").param(userId).query(String.class).optional().orElse("");
        return List.of(s.split(",")).stream().map(String::trim).filter(x -> !x.isEmpty()).toList();
    }
}
