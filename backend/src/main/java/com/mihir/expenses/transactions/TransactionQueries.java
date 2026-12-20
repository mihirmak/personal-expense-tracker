package com.mihir.expenses.transactions;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.mihir.expenses.importers.ImportException;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Read side of the ledger: the transaction list, a single transaction with its edit history, and the by-id lookup.
 * Every query is scoped to the user (a row of another user is "not found"). Writes stay in the controller for now.
 */
@Repository
public class TransactionQueries {
    /** One transaction as the UI reads it. Field names are the JSON names. needsReview and isRecurring are 0/1. */
    public record TransactionView(
            long id, long accountId, String account, String source, Long importId, String txnDate, String valueDate, long amountPaise, String direction,
            Long balanceAfterPaise, String rawDescription, String bankRef, String channel, String upiRrn, String counterpartyName, String counterpartyVpa,
            String counterpartyIfsc, String upiNote, String counterpartyKind, String txnType, Long categoryId, String category, Integer needsReview,
            String flaggedAt, String reviewNote, Integer isRecurring, String transferGroupId, Long investmentId, String investmentName, String description,
            String overridden, Long peerId, String peerAccount) {}

    public record Edit(String field, String oldValue, String newValue, String editedAt) {}

    /** A transaction plus every change made to it by hand or by a rule; serialised flat, with "edits" as one more field. */
    public record TransactionDetail(@JsonUnwrapped TransactionView transaction, List<Edit> edits) {}

    public record Page(long total, List<TransactionView> items, long flaggedCount) {}

    static final String SELECT = """
        SELECT t.id, t.account_id AS accountId, a.display_name AS account, t.source, t.import_id AS importId,
          t.txn_date AS txnDate, t.value_date AS valueDate, t.amount_paise AS amountPaise, t.direction,
          t.balance_after_paise AS balanceAfterPaise, t.raw_description AS rawDescription, t.bank_ref AS bankRef,
          t.channel, t.upi_rrn AS upiRrn, t.counterparty_name AS counterpartyName, t.counterparty_vpa AS counterpartyVpa,
          t.counterparty_bank_ifsc AS counterpartyIfsc, t.upi_note AS upiNote, t.counterparty_kind AS counterpartyKind,
          t.txn_type AS txnType, t.category_id AS categoryId, c.name AS category, t.needs_review AS needsReview,
          t.flagged_at AS flaggedAt, t.review_note AS reviewNote,
          t.is_recurring AS isRecurring, t.transfer_group_id AS transferGroupId, t.investment_id AS investmentId,
          i.name AS investmentName, t.description, t.user_overridden_fields AS overridden,
          (SELECT p.id FROM transactions p WHERE p.transfer_group_id = t.transfer_group_id AND p.id <> t.id LIMIT 1) AS peerId,
          (SELECT pa.display_name FROM transactions p JOIN accounts pa ON pa.id = p.account_id
             WHERE p.transfer_group_id = t.transfer_group_id AND p.id <> t.id LIMIT 1) AS peerAccount
        FROM transactions t JOIN accounts a ON a.id = t.account_id
        LEFT JOIN categories c ON c.id = t.category_id LEFT JOIN investments i ON i.id = t.investment_id
        """;;

    private final JdbcClient jdbc;

    public TransactionQueries(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** Filtered, paged list. Only fixed column names reach the SQL; every value is a bound parameter. */
    public Page list(long userId, Map<String, String> q) {
        StringBuilder w = new StringBuilder(" WHERE t.deleted_at IS NULL AND a.user_id = ?");
        List<Object> p = new ArrayList<>();
        p.add(userId);
        eq(q, "accountId", "t.account_id", w, p);
        eq(q, "txnType", "t.txn_type", w, p);
        eq(q, "categoryId", "t.category_id", w, p);
        eq(q, "channel", "t.channel", w, p);
        eq(q, "investmentId", "t.investment_id", w, p);
        eq(q, "id", "t.id", w, p);
        if (q.containsKey("from") && !q.get("from").isBlank()) { w.append(" AND t.txn_date >= ?"); p.add(q.get("from")); }
        if (q.containsKey("to") && !q.get("to").isBlank()) { w.append(" AND t.txn_date <= ?"); p.add(q.get("to")); }
        if ("1".equals(q.get("linkedInvestment"))) w.append(" AND t.investment_id IS NOT NULL");
        if ("1".equals(q.get("needsReview"))) w.append(" AND t.needs_review = 1");
        if ("1".equals(q.get("flagged"))) w.append(" AND t.flagged_at IS NOT NULL");
        if ("1".equals(q.get("unlinkedInvestment")))
            w.append(" AND t.investment_id IS NULL AND t.txn_type IN ('investment', 'investment_redemption')");
        if (q.containsKey("search") && !q.get("search").isBlank()) {
            String term = q.get("search").trim();
            boolean isId = term.matches("#?\\d{1,12}");   // "377" or "#377" also finds the transaction with that ID
            w.append(" AND (t.counterparty_name LIKE ? OR t.description LIKE ? OR t.raw_description LIKE ? OR t.counterparty_vpa LIKE ?")
             .append(isId ? " OR t.id = ?)" : ")");
            String s = "%" + term + "%";
            p.add(s); p.add(s); p.add(s); p.add(s);
            if (isId) p.add(Long.valueOf(term.replace("#", "")));
        }
        long total = jdbc.sql("SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id = t.account_id" + w).params(p).query(Long.class).single();
        int limit = Math.max(1, Math.min(intParam(q, "limit", 100), 500)), offset = Math.max(0, intParam(q, "offset", 0));
        List<Object> p2 = new ArrayList<>(p); p2.add(limit); p2.add(offset);
        // "sort=asc" lists oldest first; anything else keeps newest first. Only these two fixed words reach the SQL.
        String dir = "asc".equals(q.get("sort")) ? "ASC" : "DESC";
        List<TransactionView> items = jdbc.sql(SELECT + w + " ORDER BY t.txn_date " + dir + ", t.id " + dir + " LIMIT ? OFFSET ?").params(p2)
                .query(TransactionView.class).list();
        long flaggedCount = jdbc.sql("SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id = t.account_id " +
                "WHERE t.deleted_at IS NULL AND a.user_id = ? AND t.flagged_at IS NOT NULL").param(userId).query(Long.class).single();
        return new Page(total, items, flaggedCount);
    }

    /** An integer query parameter; a malformed one is the caller's mistake (400), not a server error. */
    private static int intParam(Map<String, String> q, String key, int dflt) {
        String v = q.get(key);
        if (v == null || v.isBlank()) return dflt;
        try { return Integer.parseInt(v.trim()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException(key + " must be a whole number"); }
    }

    private static void eq(Map<String, String> q, String key, String col, StringBuilder w, List<Object> p) {
        String v = q.get(key);
        if (v != null && !v.isBlank()) { w.append(" AND ").append(col).append(" = ?"); p.add(v); }
    }

    /** Several transactions at once; unknown, deleted or foreign ids are simply absent. */
    public List<TransactionView> byIds(long userId, String ids) {
        List<Object> l = new ArrayList<>();
        for (String s : ids.split(",")) {
            String t = s.trim().replace("#", "");
            if (t.matches("\\d{1,12}") && l.size() < 500 && !l.contains(Long.valueOf(t))) l.add(Long.valueOf(t));
        }
        if (l.isEmpty()) return List.of();
        String in = String.join(",", Collections.nCopies(l.size(), "?"));
        l.add(userId);
        return jdbc.sql(SELECT + " WHERE t.deleted_at IS NULL AND t.id IN (" + in + ") AND a.user_id = ? ORDER BY t.id").params(l)
                .query(TransactionView.class).list();
    }

    public TransactionDetail get(long userId, long id) {
        TransactionView t = jdbc.sql(SELECT + " WHERE t.id = ? AND a.user_id = ?").params(id, userId).query(TransactionView.class).optional()
                .orElseThrow(() -> new ImportException(404, "Transaction not found"));
        List<Edit> edits = jdbc.sql("SELECT field, old_value AS oldValue, new_value AS newValue, edited_at AS editedAt FROM transaction_edits WHERE transaction_id = ? ORDER BY id")
                .param(id).query(Edit.class).list();
        return new TransactionDetail(t, edits);
    }

    /** Rows marked as self transfers that have no other side yet, newest first. */
    public List<TransactionView> unpairedSelfTransfers(long userId) {
        return jdbc.sql(SELECT + " WHERE t.deleted_at IS NULL AND a.user_id = ? AND t.txn_type = 'self_transfer' " +
                "AND t.transfer_group_id IS NULL ORDER BY t.txn_date DESC, t.id DESC").param(userId).query(TransactionView.class).list();
    }
}
