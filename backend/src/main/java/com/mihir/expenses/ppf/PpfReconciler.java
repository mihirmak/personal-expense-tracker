package com.mihir.expenses.ppf;

import com.mihir.expenses.classify.Overrides;
import com.mihir.expenses.importers.DedupeKeys;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Matches each PPF deposit / withdrawal with the bank row on the other side (the savings debit that paid for it,
 * or the credit a withdrawal arrived as). Idempotent; runs after every bank or PPF import and when the PPF view opens.
 * Rows the user linked or unlinked by hand (match_locked = 1) are never changed here.
 */
@Component
public class PpfReconciler {
    private final JdbcClient jdbc;
    public PpfReconciler(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** The bank date may be up to 5 days before the PPF credit (NEFT / cheque clearing) or 1 day after it. */
    static final int DAYS_BEFORE = 5, DAYS_AFTER = 1;

    public void run(long userId) {
        // a bank row deleted since it was matched no longer counts as the other side
        jdbc.sql("UPDATE ppf_entries SET matched_txn_id = NULL, match_method = NULL WHERE match_locked = 0 AND matched_txn_id IN " +
                 "(SELECT id FROM transactions WHERE deleted_at IS NOT NULL) AND investment_id IN (SELECT id FROM investments WHERE user_id = ?)")
                .param(userId).update();
        List<Map<String, Object>> open = jdbc.sql("""
            SELECT e.* FROM ppf_entries e JOIN investments i ON i.id = e.investment_id
            WHERE i.user_id = ? AND e.kind <> 'interest' AND e.matched_txn_id IS NULL AND e.match_locked = 0
            ORDER BY e.entry_date, e.id""").param(userId).query().listOfRows();
        for (Map<String, Object> e : open) {
            List<Map<String, Object>> c = candidates(userId, e);
            Map<String, Object> pick = null;
            String method = null;
            List<Map<String, Object>> byRef = c.stream().filter(x -> Boolean.TRUE.equals(x.get("refMatch"))).toList();
            List<Map<String, Object>> linked = c.stream().filter(x -> Boolean.TRUE.equals(x.get("linkedToHolding"))).toList();
            List<Map<String, Object>> sameAcct = c.stream().filter(x -> Boolean.TRUE.equals(x.get("sameAccount"))).toList();
            // a leg already paired as a self transfer between two bank accounts is not the PPF deposit
            List<Map<String, Object>> free = c.stream().filter(x -> x.get("transferGroupId") == null).toList();
            if (byRef.size() == 1) { pick = byRef.get(0); method = "ref"; }
            else if (byRef.isEmpty() && c.size() == 1) { pick = c.get(0); method = "amount_date"; }
            else if (byRef.isEmpty() && linked.size() == 1) { pick = linked.get(0); method = "amount_date"; }
            else if (byRef.isEmpty() && linked.isEmpty() && sameAcct.size() == 1) { pick = sameAcct.get(0); method = "amount_date"; }
            else if (byRef.isEmpty() && linked.isEmpty() && free.size() == 1) { pick = free.get(0); method = "amount_date"; }
            if (pick != null)
                jdbc.sql("UPDATE ppf_entries SET matched_txn_id = ?, match_method = ? WHERE id = ? AND matched_txn_id IS NULL")
                        .params(pick.get("id"), method, e.get("id")).update();
        }
        linkBankSides(userId);
    }

    /**
     * Like a self transfer, both sides of a matched pair carry the link: the bank row becomes an investment (or, for a
     * withdrawal, a redemption) on the PPF holding. Rows whose type or holding the user set by hand, rows already on
     * another holding and legs paired as a transfer between two bank accounts are left alone (shown as "Found, not linked").
     */
    public void linkBankSides(long userId) {
        jdbc.sql("""
            UPDATE transactions SET
              investment_id = (SELECT e.investment_id FROM ppf_entries e WHERE e.matched_txn_id = transactions.id),
              txn_type = CASE WHEN transactions.direction = 'debit' THEN 'investment' ELSE 'investment_redemption' END,
              category_id = COALESCE((SELECT id FROM categories WHERE name = 'Investment' AND user_id IS NULL), category_id),
              needs_review = 0,
              updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now')
            WHERE id IN (SELECT e.matched_txn_id FROM ppf_entries e JOIN investments i ON i.id = e.investment_id
                         WHERE i.user_id = ? AND e.matched_txn_id IS NOT NULL AND e.kind <> 'interest')
              AND deleted_at IS NULL AND transfer_group_id IS NULL
              AND (investment_id IS NULL OR investment_id = (SELECT e.investment_id FROM ppf_entries e WHERE e.matched_txn_id = transactions.id))
              AND /*NOT_OVERRIDDEN*/
              AND NOT (investment_id IS NOT NULL AND txn_type IN ('investment','investment_redemption'))"""
                .replace("/*NOT_OVERRIDDEN*/", Overrides.hasNot("", "investmentId") + " AND " + Overrides.hasNot("", "txnType"))).param(userId).update();
    }

    private static final Pattern ACCOUNT_DIGITS = Pattern.compile("\\d{9,}");

    /**
     * The PPF holding a bank row pays into (or a withdrawal comes from), when its description carries the PPF account
     * number of a holding that has an imported statement, e.g. "WDL TFR INB PPF ACCOUNT 0012345678901 OF ...".
     * Compared by hash, leading zeros ignored. Null when the description names no known PPF account.
     */
    public Long holdingForDescription(long userId, String raw) {
        if (raw == null) return null;
        Matcher m = ACCOUNT_DIGITS.matcher(raw);
        while (m.find()) {
            String run = m.group();
            if (run.length() > 18) continue;   // a reference number, not an account
            String digits = run.replaceFirst("^0+", "");
            if (digits.length() < 9) continue;
            Long h = jdbc.sql("SELECT id FROM investments WHERE user_id = ? AND kind = 'ppf' AND external_ref_hash IN (?, ?) ORDER BY id LIMIT 1")
                    .params(userId, DedupeKeys.sha256(digits), DedupeKeys.sha256(run)).query(Long.class).optional().orElse(null);
            if (h != null) return h;
        }
        return null;
    }

    /** Id of the Investment category, if the user has one. */
    public Long investmentCategoryId() {
        return jdbc.sql("SELECT id FROM categories WHERE name = 'Investment' AND user_id IS NULL ORDER BY id LIMIT 1").query(Long.class).optional().orElse(null);
    }

    /**
     * Bank rows that could be the other side of a PPF entry: opposite direction, same amount, close in date, the
     * user's own account and not already matched to another PPF entry. Best first.
     */
    public List<Map<String, Object>> candidates(long userId, Map<String, Object> e) {
        LocalDate d = LocalDate.parse(String.valueOf(e.get("entry_date")));
        String bankDirection = "credit".equals(e.get("direction")) ? "debit" : "credit";
        long holding = ((Number) e.get("investment_id")).longValue();
        List<Map<String, Object>> rows = jdbc.sql("""
            SELECT t.id, substr(t.txn_date, 1, 10) AS txnDate, t.amount_paise AS amountPaise, t.direction, t.txn_type AS txnType,
                   t.investment_id AS investmentId, t.transfer_group_id AS transferGroupId, t.raw_description AS rawDescription, t.bank_ref AS bankRef,
                   COALESCE(t.counterparty_name, t.description, t.raw_description) AS description,
                   a.display_name AS account, a.institution, a.account_number_last4 AS accountLast4
            FROM transactions t JOIN accounts a ON a.id = t.account_id
            WHERE a.user_id = ? AND t.deleted_at IS NULL AND t.direction = ? AND t.amount_paise = ?
              AND substr(t.txn_date, 1, 10) BETWEEN ? AND ?
              AND NOT EXISTS (SELECT 1 FROM ppf_entries m WHERE m.matched_txn_id = t.id AND m.id <> ?)
            ORDER BY t.txn_date, t.id""")
                .params(userId, bankDirection, e.get("amount_paise"), d.minusDays(DAYS_BEFORE).toString(), d.plusDays(DAYS_AFTER).toString(), e.get("id"))
                .query().listOfRows();
        String ref = str(e.get("source_ref"));
        String bank = str(e.get("source_bank")), last4 = str(e.get("source_account_last4"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            boolean refMatch = ref != null && ref.length() >= 6 && (
                    String.valueOf(r.get("rawDescription")).toUpperCase().contains(ref.toUpperCase())
                    || DedupeKeys.normalizeRef(ref).equals(DedupeKeys.normalizeRef(str(r.get("bankRef")))));
            boolean linked = r.get("investmentId") != null && ((Number) r.get("investmentId")).longValue() == holding;
            boolean sameAccount = last4 != null && last4.equals(r.get("accountLast4"));
            boolean sameBank = bank != null && bank.equalsIgnoreCase(String.valueOf(r.get("institution")));
            long days = Math.abs(ChronoUnit.DAYS.between(d, LocalDate.parse(String.valueOf(r.get("txnDate")))));
            m.put("refMatch", refMatch);
            m.put("linkedToHolding", linked);
            m.put("sameAccount", sameAccount);
            m.put("daysApart", days);
            m.put("score", (refMatch ? 1000 : 0) + (linked ? 100 : 0) + (sameAccount ? 20 : sameBank ? 10 : 0) - days);
            m.remove("rawDescription");
            out.add(m);
        }
        out.sort(Comparator.comparingLong((Map<String, Object> x) -> ((Number) x.get("score")).longValue()).reversed());
        return out;
    }

    /**
     * Whether the bank side of a PPF entry dated {@code d} should be in the imported data: some committed bank
     * statement of the paying account (or, if the PPF row does not say which account paid, of any account) covers that date.
     */
    public boolean bankCovered(long userId, String d, String sourceBank, String sourceLast4) {
        String acct = sourceLast4 != null ? " AND a.account_number_last4 = '" + sourceLast4.replaceAll("\\D", "") + "'"
                : sourceBank != null ? " AND upper(a.institution) = '" + sourceBank.toUpperCase().replaceAll("[^A-Z]", "") + "'" : "";
        return jdbc.sql("SELECT COUNT(*) FROM statement_imports s JOIN accounts a ON a.id = s.account_id WHERE a.user_id = ? " +
                        "AND s.status = 'committed' AND s.period_from <= ? AND s.period_to >= ?" + acct)
                .params(userId, d, d).query(Long.class).single() > 0;
    }

    static String str(Object o) { return o == null || String.valueOf(o).isBlank() ? null : String.valueOf(o); }
}
