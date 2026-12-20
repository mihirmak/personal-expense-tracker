package com.mihir.expenses.reports;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Income and spend over any date range: one month, a financial year (Apr–Mar) or custom dates; the UI picks the range.
 * Reads the same counting view as the Money flow page (v_txn_effect, migration V23), so its totals match that page by construction.
 * Card-bill payments are returned separately (cardBillsPaise); the Reports page adds them to spend. Only the part of a payment
 * that no imported card statement accounts for is returned there (the rest is itemised on the card rows, which count as spend
 * themselves); cardBillsCoveredPaise is the part that is.
 */
@Service
public class PeriodReportService {
    /** Sums over a date range or one month, from the shared counting view. cardBillsPaise is only the part no card statement accounts for. */
    public record PeriodTotals(long incomePaise, long spendPaise, long investedPaise, long redeemedPaise, long returnsPaise, long familyPaise,
                               long cardBillsPaise, long cardBillsCoveredPaise, long incomeCount, long spendCount, long cardBillsCount, long totalCount,
                               long ppfInterestPaise) {
        PeriodTotals withPpfInterest(long paise) {
            return new PeriodTotals(incomePaise, spendPaise, investedPaise, redeemedPaise, returnsPaise, familyPaise, cardBillsPaise, cardBillsCoveredPaise,
                    incomeCount, spendCount, cardBillsCount, totalCount, paise);
        }
    }

    /** The same sums for one calendar month. Serialised flat: {@code month} next to the totals' fields. */
    public record PeriodMonth(String month, @com.fasterxml.jackson.annotation.JsonUnwrapped PeriodTotals totals) {}

    public record CategoryTotal(Long categoryId, String category, String parentCategory, long amountPaise, long count) {}

    public record PeriodReport(String from, String to, PeriodTotals totals, List<PeriodMonth> byMonth, List<CategoryTotal> incomeByCategory,
                               List<CategoryTotal> spendByCategory) {}

    public record Bounds(String firstDate, String lastDate) {}

    /** A transaction behind one number of the report. */
    public record DrillRow(long id, String txnDate, String account, String txnType, String direction, Long amountPaise, Long uncoveredPaise,
                           String description, String category) {}

    private final JdbcClient jdbc;
    public PeriodReportService(JdbcClient jdbc) { this.jdbc = jdbc; }

    private static final Map<String, String> F = ReportService.FLOW_FLAGS;
    /** Rows of the user inside the date range, from the shared counting view (V23): the same rules as the Money flow page. */
    private static final String SCOPE = "e.user_id = ? AND e.txn_date >= ? AND e.txn_date < ?";

    private static final String SUMS = """
        COALESCE(SUM(e.income_paise), 0) AS incomePaise, COALESCE(SUM(e.spend_paise), 0) AS spendPaise,
        COALESCE(SUM(e.invested_paise), 0) AS investedPaise, COALESCE(SUM(e.redeemed_paise), 0) AS redeemedPaise,
        COALESCE(SUM(e.returns_paise), 0) AS returnsPaise, COALESCE(SUM(e.family_paise), 0) AS familyPaise,
        COALESCE(SUM(e.card_bill_paise - e.card_bill_covered_paise), 0) AS cardBillsPaise,
        COALESCE(SUM(e.card_bill_covered_paise), 0) AS cardBillsCoveredPaise,
        COALESCE(SUM(e.is_income), 0) AS incomeCount, COALESCE(SUM(e.is_spend), 0) AS spendCount,
        COALESCE(SUM(e.is_card_bill_uncovered), 0) AS cardBillsCount, COUNT(*) AS totalCount, 0 AS ppfInterestPaise""";

    /** Inclusive [from, to] as ISO dates; returns {from, toExclusive}. */
    private static String[] range(String from, String to) {
        LocalDate f, t;
        try { f = LocalDate.parse(from); t = LocalDate.parse(to); }
        catch (DateTimeParseException | NullPointerException e) { throw new IllegalArgumentException("from and to must be dates like 2025-04-01"); }
        if (t.isBefore(f)) throw new IllegalArgumentException("'to' is before 'from'");
        return new String[] { f.toString(), t.plusDays(1).toString() };
    }

    /** First and last transaction date of the user, so the UI can offer only months / financial years that have data. */
    public Bounds bounds(long userId) {
        return jdbc.sql("""
            SELECT MIN(substr(txn_date, 1, 10)) AS firstDate, MAX(substr(txn_date, 1, 10)) AS lastDate FROM transactions t
            WHERE t.deleted_at IS NULL AND t.account_id IN (SELECT id FROM accounts WHERE user_id = ?)""")
            .param(userId).query(Bounds.class).single();
    }

    public PeriodReport report(long userId, String from, String to) {
        String[] r = range(from, to);
        long uid = userId;
        PeriodTotals totals = jdbc.sql("SELECT " + SUMS + " FROM v_txn_effect e WHERE " + SCOPE).params(uid, r[0], r[1]).query(PeriodTotals.class).single();
        // PPF interest is credited inside the PPF account (no bank row): counted in net invested, never as income
        Map<String, Long> ppfByMonth = new TreeMap<>();
        for (Map<String, Object> m : jdbc.sql("""
                SELECT strftime('%Y-%m', pe.entry_date) AS month, SUM(pe.amount_paise) AS paise FROM ppf_entries pe
                WHERE pe.kind = 'interest' AND pe.investment_id IN (SELECT id FROM investments WHERE user_id = ?)
                  AND pe.entry_date >= ? AND pe.entry_date < ? GROUP BY month""").params(uid, r[0], r[1]).query().listOfRows())
            ppfByMonth.put((String) m.get("month"), ((Number) m.get("paise")).longValue());
        totals = totals.withPpfInterest(ppfByMonth.values().stream().mapToLong(Long::longValue).sum());
        List<PeriodMonth> byMonth = new ArrayList<>();
        for (Map<String, Object> m : jdbc.sql("SELECT e.month AS month, " + SUMS + " FROM v_txn_effect e WHERE " + SCOPE +
                " GROUP BY e.month ORDER BY e.month").params(uid, r[0], r[1]).query().listOfRows()) {
            String month = (String) m.get("month");
            byMonth.add(new PeriodMonth(month, totalsOf(m).withPpfInterest(ppfByMonth.getOrDefault(month, 0L))));
        }
        return new PeriodReport(r[0], LocalDate.parse(r[1]).minusDays(1).toString(), totals, byMonth,
                byCategory("income", "e.return_amount_paise", uid, r), byCategory("spend", "e.signed_paise", uid, r));
    }

    private static long n(Map<String, Object> m, String k) { return ((Number) m.get(k)).longValue(); }

    /** The sums of one grouped row (a month). */
    private static PeriodTotals totalsOf(Map<String, Object> m) {
        return new PeriodTotals(n(m, "incomePaise"), n(m, "spendPaise"), n(m, "investedPaise"), n(m, "redeemedPaise"), n(m, "returnsPaise"), n(m, "familyPaise"),
                n(m, "cardBillsPaise"), n(m, "cardBillsCoveredPaise"), n(m, "incomeCount"), n(m, "spendCount"), n(m, "cardBillsCount"), n(m, "totalCount"), 0);
    }

    private List<CategoryTotal> byCategory(String kind, String amountExpr, long uid, String[] r) {
        return jdbc.sql("SELECT c.id AS categoryId, COALESCE(c.name, 'Uncategorised') AS category, p.name AS parentCategory, " +
                "SUM(" + amountExpr + ") AS amountPaise, COUNT(*) AS count " +
                "FROM v_txn_effect e JOIN transactions t ON t.id = e.id LEFT JOIN categories c ON c.id = t.category_id LEFT JOIN categories p ON p.id = c.parent_id " +
                "WHERE " + SCOPE + " AND (" + F.get(kind) + ") GROUP BY c.id ORDER BY amountPaise DESC")
            .params(uid, r[0], r[1]).query(CategoryTotal.class).list();
    }

    /** The transactions behind one number: kind = income | spend | cardBills, optional categoryId ("none" = uncategorised), optional month (YYYY-MM). */
    public List<DrillRow> transactions(long userId, String from, String to, String kind, String categoryId, String month) {
        String filter = F.get(kind);
        if (filter == null || !(kind.equals("income") || kind.equals("spend") || kind.equals("cardBills")))
            throw new IllegalArgumentException("kind must be income, spend or cardBills");
        String[] r = range(from, to);
        List<Object> params = new ArrayList<>(List.of(userId, r[0], r[1]));
        StringBuilder where = new StringBuilder(SCOPE + " AND (" + filter + ")");
        if (kind.equals("cardBills")) where.append(" AND e.uncovered_paise > 0");   // only the part no card statement accounts for
        if (categoryId != null && !categoryId.isBlank()) {
            if (categoryId.equals("none")) where.append(" AND t.category_id IS NULL");
            else {
                try { params.add(Long.parseLong(categoryId)); } catch (NumberFormatException e) { throw new IllegalArgumentException("Bad categoryId"); }
                where.append(" AND t.category_id = ?");
            }
        }
        if (month != null && !month.isBlank()) {
            if (!month.matches("\\d{4}-\\d{2}")) throw new IllegalArgumentException("month must look like 2025-04");
            where.append(" AND e.month = ?"); params.add(month);
        }
        String amount = kind.equals("income") ? "e.return_amount_paise" : "e.amount_paise";   // a redemption: only its gain
        return jdbc.sql("""
            SELECT t.id, t.txn_date AS txnDate, a.display_name AS account, t.txn_type AS txnType, t.direction,
                   """ + amount + " AS amountPaise, e.uncovered_paise AS uncoveredPaise," + """
                   COALESCE(t.counterparty_name, t.description, t.raw_description) AS description, c.name AS category
            FROM v_txn_effect e JOIN transactions t ON t.id = e.id JOIN accounts a ON a.id = t.account_id LEFT JOIN categories c ON c.id = t.category_id
            WHERE """ + " " + where + " ORDER BY t.txn_date DESC, t.id DESC").params(params).query(DrillRow.class).list();
    }
}
