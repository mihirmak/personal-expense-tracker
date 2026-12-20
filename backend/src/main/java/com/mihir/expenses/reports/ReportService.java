package com.mihir.expenses.reports;

import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Phase-1 "sanity" views: money flow per month and per-account reconciliation. Not the later reports. */
@Service
public class ReportService {
    /** One month of money flow. ppfInterestPaise is credited inside the PPF account, so it is not in returnsPaise (see {@code withPpfInterest}). */
    public record MoneyFlowMonth(String month, long incomePaise, long spendPaise, long cardSpendPaise, long investedPaise, long cardInvestedPaise,
                                 long redeemedPaise, long returnsPaise, long familyPaise, long cardBillsPaise, long cardBillsCoveredPaise,
                                 long selfOutPaise, long selfInPaise, long ppfInterestPaise, long totalCount, long countedCount) {
        static MoneyFlowMonth empty(String month, long ppfInterestPaise) {
            return new MoneyFlowMonth(month, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, ppfInterestPaise, 0, 0);
        }
        MoneyFlowMonth withPpfInterest(long paise) {
            return new MoneyFlowMonth(month, incomePaise, spendPaise, cardSpendPaise, investedPaise, cardInvestedPaise, redeemedPaise, returnsPaise,
                    familyPaise, cardBillsPaise, cardBillsCoveredPaise, selfOutPaise, selfInPaise, paise, totalCount, countedCount);
        }
    }

    /** A transaction behind one money-flow cell. netPaise is signed by direction (credits negative). */
    public record FlowTransaction(long id, String txnDate, String account, String txnType, String direction, Long amountPaise, Long uncoveredPaise,
                                  Long netPaise, String description, String category, @org.springframework.lang.Nullable String investment) {}

    /** One account-month of the reconciliation: opening + in - out should equal closing, and closing should match the statement's own figure when it states one. */
    public record SanityRow(long accountId, String account, String month, long openingPaise, long inPaise, long outPaise, long selfInPaise,
                            long selfOutPaise, long investedPaise, long redeemedPaise, long closingPaise, boolean reconciles, Boolean matchesStatement) {}

    private final JdbcClient jdbc;
    public ReportService(JdbcClient jdbc) { this.jdbc = jdbc; }

    /**
     * One row per month. Every column is a SUM over {@code v_txn_effect} (migration V23), the only place the counting rules
     * (what is income, spend, invested, redeemed, returns, family, card bills) are written down. Reports use the same view.
     */
    static final String FLOW_SQL = """
        SELECT e.month AS month,
               SUM(e.income_paise) AS incomePaise, SUM(e.spend_paise) AS spendPaise, SUM(e.card_spend_paise) AS cardSpendPaise,
               SUM(e.invested_paise) AS investedPaise, SUM(e.card_invested_paise) AS cardInvestedPaise,
               SUM(e.redeemed_paise) AS redeemedPaise, SUM(e.returns_paise) AS returnsPaise, SUM(e.family_paise) AS familyPaise,
               SUM(e.card_bill_paise) AS cardBillsPaise, SUM(e.card_bill_covered_paise) AS cardBillsCoveredPaise,
               SUM(e.self_out_paise) AS selfOutPaise, SUM(e.self_in_paise) AS selfInPaise, 0 AS ppfInterestPaise,
               COUNT(*) AS totalCount, SUM(e.counted) AS countedCount
        FROM v_txn_effect e WHERE e.user_id = ?
        GROUP BY e.month ORDER BY e.month DESC""";

    public List<MoneyFlowMonth> moneyFlow(long userId) {
        return withPpfInterest(userId, jdbc.sql(FLOW_SQL).param(userId).query(MoneyFlowMonth.class).list());
    }

    /**
     * PPF interest is credited inside the PPF account, so no bank row carries it and it is not in returnsPaise. It is sent
     * alongside, only to explain why the Investments tab's returns are higher. A month with PPF interest but no transactions
     * still gets a row, so the totals match the Investments tab.
     */
    private List<MoneyFlowMonth> withPpfInterest(long userId, List<MoneyFlowMonth> flow) {
        Map<String, MoneyFlowMonth> months = new TreeMap<>(Comparator.reverseOrder());
        for (MoneyFlowMonth m : flow) months.put(m.month(), m);
        for (Map<String, Object> p : jdbc.sql("""
                SELECT strftime('%Y-%m', pe.entry_date) AS month, SUM(pe.amount_paise) AS paise FROM ppf_entries pe
                WHERE pe.kind = 'interest' AND pe.investment_id IN (SELECT id FROM investments WHERE user_id = ?)
                GROUP BY month""").param(userId).query().listOfRows()) {
            String month = (String) p.get("month");
            long paise = ((Number) p.get("paise")).longValue();
            MoneyFlowMonth cur = months.get(month);
            months.put(month, cur == null ? MoneyFlowMonth.empty(month, paise) : cur.withPpfInterest(paise));
        }
        return new ArrayList<>(months.values());
    }

    /** Which view flag lists the transactions behind each money-flow column; the same flag the column's SUM is built on (V23). */
    static final Map<String, String> FLOW_FLAGS = Map.of(
        "income", "e.is_income = 1", "spend", "e.is_spend = 1", "invested", "e.is_invested = 1", "redeemed", "e.is_redeemed = 1",
        "returns", "e.is_returns = 1", "family", "e.is_family_flow = 1", "cardBills", "e.is_card_bill = 1",
        "selfOut", "e.is_self_out = 1", "selfIn", "e.is_self_in = 1");

    /** Every transaction that feeds one cell of the money-flow table (same flag as the column's total). */
    public List<FlowTransaction> flowTransactions(long userId, String month, String kind) {
        String filter = "uncounted".equals(kind) ? "e.counted = 0" : FLOW_FLAGS.get(kind);
        if (filter == null) throw new IllegalArgumentException("Unknown money-flow column: " + kind);
        // a paired redemption is split: its principal under "redeemed", the rest under "returns"
        String amount = "redeemed".equals(kind) ? "e.principal_paise" : "returns".equals(kind) || "income".equals(kind) ? "e.return_amount_paise" : "e.amount_paise";
        return jdbc.sql("""
            SELECT t.id, t.txn_date AS txnDate, a.display_name AS account, t.txn_type AS txnType, t.direction,
                   """ + amount + " AS amountPaise, e.uncovered_paise AS uncoveredPaise," + """
                   CASE WHEN t.direction = 'credit' THEN -1 ELSE 1 END * (""" + amount + """
) AS netPaise,
                   COALESCE(t.counterparty_name, t.description, t.raw_description) AS description, c.name AS category,
                   i.name AS investment
            FROM v_txn_effect e JOIN transactions t ON t.id = e.id JOIN accounts a ON a.id = t.account_id
            LEFT JOIN categories c ON c.id = t.category_id LEFT JOIN investments i ON i.id = t.investment_id
            WHERE e.user_id = ? AND e.month = ? AND (""" + filter + """
            ) ORDER BY t.txn_date DESC, t.id DESC""").params(userId, month).query(FlowTransaction.class).list();
    }

    public List<SanityRow> sanity(long userId) {
        List<Map<String, Object>> rows = jdbc.sql("""
            SELECT t.account_id AS accountId, a.display_name AS account, strftime('%Y-%m', t.txn_date) AS month,
                   t.direction, t.amount_paise AS amount, t.balance_after_paise AS bal, t.txn_type AS type,
                   COALESCE(i.kind = 'family', 0) AS family
            FROM transactions t JOIN accounts a ON a.id = t.account_id LEFT JOIN investments i ON i.id = t.investment_id
            WHERE t.source = 'bank_import' AND t.deleted_at IS NULL AND a.user_id = ? AND a.kind <> 'credit_card' ORDER BY t.account_id, t.txn_date, t.id""").param(userId).query().listOfRows();
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String key = r.get("accountId") + "|" + r.get("month");
            Map<String, Object> m = out.get(key);
            long amt = ((Number) r.get("amount")).longValue(), bal = ((Number) r.get("bal")).longValue();
            boolean debit = "debit".equals(r.get("direction"));
            if (m == null) {
                m = new LinkedHashMap<>();
                m.put("accountId", r.get("accountId")); m.put("account", r.get("account")); m.put("month", r.get("month"));
                m.put("openingPaise", debit ? bal + amt : bal - amt);
                for (String k : List.of("inPaise", "outPaise", "selfInPaise", "selfOutPaise", "investedPaise", "redeemedPaise")) m.put(k, 0L);
                out.put(key, m);
            }
            add(m, debit ? "outPaise" : "inPaise", amt);
            String type = (String) r.get("type");
            if ("self_transfer".equals(type)) add(m, debit ? "selfOutPaise" : "selfInPaise", amt);
            if (((Number) r.get("family")).intValue() != 0) type = null;   // family money is not an investment (v_txn_effect, V23)
            if ("investment".equals(type) && debit) add(m, "investedPaise", amt);
            if ("investment_redemption".equals(type) && !debit) add(m, "redeemedPaise", amt);
            m.put("closingPaise", bal);
        }
        for (Map<String, Object> m : out.values()) {
            long expected = (Long) m.get("openingPaise") + (Long) m.get("inPaise") - (Long) m.get("outPaise");
            m.put("reconciles", expected == (Long) m.get("closingPaise"));
            // does the month's closing equal the closing balance the statement itself states?
            List<Long> stated = jdbc.sql("SELECT closing_balance_paise FROM statement_imports WHERE account_id = ? AND status = 'committed' " +
                    "AND strftime('%Y-%m', period_to) = ?").params(m.get("accountId"), m.get("month")).query(Long.class).list();
            m.put("matchesStatement", stated.isEmpty() ? null : stated.contains((Long) m.get("closingPaise")));
        }
        List<SanityRow> list = new ArrayList<>();
        for (Map<String, Object> m : out.values())
            list.add(new SanityRow(num(m.get("accountId")), (String) m.get("account"), (String) m.get("month"), num(m.get("openingPaise")), num(m.get("inPaise")),
                    num(m.get("outPaise")), num(m.get("selfInPaise")), num(m.get("selfOutPaise")), num(m.get("investedPaise")), num(m.get("redeemedPaise")),
                    num(m.get("closingPaise")), (Boolean) m.get("reconciles"), (Boolean) m.get("matchesStatement")));
        list.sort(Comparator.comparing(SanityRow::month).reversed());
        return list;
    }

    private static long num(Object o) { return ((Number) o).longValue(); }

    private static void add(Map<String, Object> m, String k, long v) { m.put(k, (Long) m.get(k) + v); }
}
