package com.mihir.expenses.investments;

import java.time.Clock;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class InvestmentService {
    /** One holding with its amounts over the requested date range. Column names are the JSON names; hasLedger and fullyRedeemed are 0/1. */
    public record Holding(long id, String kind, String institution, String name, String refLast4, String openedOn, Long interestRateBps, String maturityDate,
                          Long maturityAmountPaise, String status, String source, Integer hasLedger, Long investedPaise, Long returnsPaise, Long redeemedPaise,
                          Long principalPaise, String startDate, Long latestValuePaise, String latestValueDate, Integer fullyRedeemed, Long unpairedCount) {}

    public record Valuation(String asOf, long valuePaise, String source) {}
    public record Company(String name) {}

    /** A holding plus its value history and the companies it holds; serialised flat. */
    public record HoldingDetail(@com.fasterxml.jackson.annotation.JsonUnwrapped Holding holding, List<Valuation> valuations, List<Company> companies) {}

    /**
     * A row behind one cell of the holdings table. Transaction rows fill the first group; value-history rows ("value" cell) fill id, asOf, valuePaise and source.
     * The hand-entered opening balance is a row with a null id.
     */
    public record CellRow(Long id, String txnDate, String account, String txnType, String direction, Long amountPaise, Long netPaise, String description,
                          String category, String asOf, Long valuePaise, String source) {}

    public record NewHolding(String clientRequestId, String kind, String institution, String name, String invested, String maturityAmount, String interestRate,
                             String openedOn, String maturityDate, String currentValue, String asOf) {}
    public record TermsRequest(String maturityDate, String interestRate, String maturityAmount) {}
    public record ValuationRequest(String clientRequestId, String asOf, String value) {}
    public record ContributionRequest(String clientRequestId, String amount, String accountId, String date, String description) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    public InvestmentService(JdbcClient jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    private void requireOwn(long userId, long id) {
        if (jdbc.sql("SELECT COUNT(*) FROM investments WHERE id = ? AND user_id = ?").params(id, userId).query(Long.class).single() == 0)
            throw new ImportException(404, "Holding not found");
    }

    private static String orDefault(String v, String d) { return v == null || v.isBlank() ? d : v; }

    public List<Holding> list(long userId, String from, String to) {
        boolean ranged = !orDefault(from, "").isEmpty() || !orDefault(to, "").isEmpty();
        return jdbc.sql(InvestmentSql.LIST + " WHERE i.user_id = :uid ORDER BY i.kind, i.name")
                .param("uid", userId).param("ranged", ranged ? 1 : 0)
                .param("from", orDefault(from, "0000-01-01")).param("to", orDefault(to, "9999-12-31"))
                .query(Holding.class).list();
    }

    public HoldingDetail get(long userId, long id, String from, String to) {
        boolean ranged = !orDefault(from, "").isEmpty() || !orDefault(to, "").isEmpty();
        String f = orDefault(from, "0000-01-01"), t = orDefault(to, "9999-12-31");
        Holding inv = jdbc.sql(InvestmentSql.LIST + " WHERE i.id = :id AND i.user_id = :uid").param("id", id).param("uid", userId)
                .param("ranged", ranged ? 1 : 0).param("from", f).param("to", t).query(Holding.class).optional()
                .orElseThrow(() -> new ImportException(404, "Holding not found"));
        List<Valuation> valuations = jdbc.sql("SELECT as_of_date AS asOf, value_paise AS valuePaise, source FROM investment_valuations WHERE investment_id = ? AND as_of_date <= ? ORDER BY as_of_date DESC")
                .params(id, t).query(Valuation.class).list();
        List<Company> companies = jdbc.sql("SELECT symbol_or_company AS name FROM investment_holdings_detail WHERE investment_id = ? ORDER BY 1")
                .param(id).query(Company.class).list();
        return new HoldingDetail(inv, valuations, companies);
    }

    /**
     * Everything behind one cell of the holdings table: kind = invested | redeemed | returns | net | value.
     * netPaise is the signed contribution to the cell (redemptions are negative in "net").
     * The hand-entered opening balance is included as a row without an id, exactly when the cell's total includes it.
     */
    public List<CellRow> cell(long userId, long id, String kind, String from, String to) {
        requireOwn(userId, id);
        boolean ranged = !orDefault(from, "").isEmpty() || !orDefault(to, "").isEmpty();
        String f = orDefault(from, "0000-01-01"), t = orDefault(to, "9999-12-31");
        if ("value".equals(kind))
            return jdbc.sql("SELECT id, NULL AS txnDate, NULL AS account, NULL AS txnType, NULL AS direction, NULL AS amountPaise, NULL AS netPaise, NULL AS description, NULL AS category, " +
                            "as_of_date AS asOf, value_paise AS valuePaise, source FROM investment_valuations " +
                            "WHERE investment_id = ? AND as_of_date <= ? ORDER BY as_of_date DESC, id DESC").params(id, t).query(CellRow.class).list();
        String filter = InvestmentSql.CELL_FILTERS.get(kind);
        if (filter == null) throw new IllegalArgumentException("Unknown investment column: " + kind);
        boolean ledger = jdbc.sql("SELECT COUNT(*) FROM ppf_entries WHERE investment_id = ?").param(id).query(Long.class).single() > 0;
        List<CellRow> ledgerRows = new ArrayList<>();
        if (ledger) {
            // PPF ledger rows (no transaction id), then only those bank rows the ledger does not cover yet (returns: all of them)
            String kinds = switch (kind) {
                case "invested" -> "'deposit'";
                case "redeemed" -> "'withdrawal'";
                case "returns" -> "'interest'";
                default -> "'deposit','withdrawal'";
            };
            ledgerRows.addAll(jdbc.sql("""
                SELECT NULL AS id, pe.entry_date AS txnDate, 'PPF statement' AS account, pe.kind AS txnType,
                       CASE WHEN pe.kind = 'deposit' THEN 'debit' ELSE 'credit' END AS direction, pe.amount_paise AS amountPaise,
                       CASE WHEN :kind = 'net' AND pe.kind = 'withdrawal' THEN -pe.amount_paise ELSE pe.amount_paise END AS netPaise,
                       pe.raw_description AS description, NULL AS category, NULL AS asOf, NULL AS valuePaise, NULL AS source
                FROM ppf_entries pe WHERE pe.investment_id = :id AND pe.kind IN (""" + kinds + """
                ) AND pe.entry_date BETWEEN :from AND :to ORDER BY pe.entry_date DESC, pe.id DESC""")
                    .param("id", id).param("kind", kind).param("from", f).param("to", t).query(CellRow.class).list());
            if (!"returns".equals(kind)) filter = InvestmentSql.uncoveredByLedger(filter);
        }
        // for a paired redemption show the portion this cell counts; "invested" to date shows what is still invested
        String amount = InvestmentSql.cellAmount(kind, ranged, ledger);
        List<CellRow> rows = new ArrayList<>(jdbc.sql(InvestmentSql.cellRows(amount, filter))
                .param("id", id).param("kind", kind).param("from", f).param("to", t).query(CellRow.class).list());
        if ("invested".equals(kind) && !ranged) rows.removeIf(r -> r.amountPaise() == null || r.amountPaise() == 0);
        rows.addAll(ledgerRows);
        if (!ledger && ("invested".equals(kind) || "net".equals(kind))) {
            Map<String, Object> h = jdbc.sql("SELECT opened_on AS openedOn, opening_invested_paise AS opening FROM investments WHERE id = ?")
                    .param(id).query().singleRow();
            long opening = h.get("opening") == null ? 0 : ((Number) h.get("opening")).longValue();
            String openedOn = h.get("openedOn") == null ? null : h.get("openedOn").toString();
            boolean inRange = !ranged || (openedOn != null && openedOn.compareTo(f) >= 0 && openedOn.compareTo(t) <= 0);
            if ("invested".equals(kind) && !ranged)
                opening -= jdbc.sql("SELECT COALESCE(SUM(principal_paise), 0) FROM valid_redemption_pairs WHERE investment_id = ? AND investment_txn_id IS NULL")
                        .param(id).query(Long.class).single();
            if (opening != 0 && inRange) {
                rows.add(new CellRow(null, openedOn, null, "opening balance", "debit", opening, opening,
                        "Invested before tracking began (entered when the holding was added)", null, null, null, null));
            }
        }
        return rows;
    }

    /** Manual holding: shares, MFs, NPS, gold, other banks... Idempotent via clientRequestId. */
    public HoldingDetail add(long userId, NewHolding b) {
        String req = need(b.clientRequestId(), "clientRequestId"), kind = need(b.kind(), "kind"), inst = need(b.institution(), "institution"), name = need(b.name(), "name");
        Long invested = b.invested() == null ? 0L : Money.parse(b.invested());
        Long maturityAmt = Money.parse(b.maturityAmount());
        Long rateBps = "fd".equals(kind) ? parseRateBps(b.interestRate()) : null;
        jdbc.sql("INSERT OR IGNORE INTO investments (user_id, kind, institution, name, external_ref_hash, opened_on, maturity_date, maturity_amount_paise, " +
                 "interest_rate_bps, opening_invested_paise, source, client_request_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'manual', ?)")
                .params(userId, kind, inst, name, "manual:" + req, blankNull(b.openedOn()), blankNull(b.maturityDate()), maturityAmt,
                        rateBps, invested == null ? 0 : invested, req).update();
        long id = jdbc.sql("SELECT id FROM investments WHERE client_request_id = ?").param(req).query(Long.class).single();
        if (b.currentValue() != null && !b.currentValue().isBlank()) {
            String asOf = b.asOf() == null || b.asOf().isBlank() ? LocalDate.now(clock).toString() : b.asOf();
            addValuation(userId, id, new ValuationRequest(req + ":opening", asOf, b.currentValue()));
        }
        return get(userId, id, null, null);
    }

    /** FD terms: interest rate (% p.a.), maturity date and maturity amount. Blank clears a field. FDs only. */
    public HoldingDetail terms(long userId, long id, TermsRequest b) {
        requireOwn(userId, id);
        if (!"fd".equals(jdbc.sql("SELECT kind FROM investments WHERE id = ?").param(id).query(String.class).single()))
            throw new ImportException(422, "Interest rate and maturity can only be set on fixed deposits");
        String md = blankNull(b.maturityDate());
        if (md != null) md = LocalDate.parse(md).toString();
        jdbc.sql("UPDATE investments SET interest_rate_bps = ?, maturity_date = ?, maturity_amount_paise = ? WHERE id = ? AND user_id = ?")
                .params(parseRateBps(b.interestRate()), md, Money.parse(b.maturityAmount()), id, userId).update();
        return get(userId, id, null, null);
    }

    private static Long parseRateBps(String s) {
        if (s == null || s.isBlank()) return null;
        java.math.BigDecimal r;
        try { r = new java.math.BigDecimal(s.trim().replace("%", "")); } catch (NumberFormatException e) { throw new IllegalArgumentException("interest rate must be a number, like 7.25"); }
        if (r.signum() < 0 || r.compareTo(new java.math.BigDecimal("100")) > 0) throw new IllegalArgumentException("interest rate must be between 0 and 100");
        return r.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValue();
    }

    public HoldingDetail addValuation(long userId, long id, ValuationRequest b) {
        requireOwn(userId, id);
        Long v = Money.parse(b.value());
        if (v == null) throw new IllegalArgumentException("value is required");
        jdbc.sql("INSERT OR IGNORE INTO investment_valuations (investment_id, as_of_date, value_paise, source, client_request_id) VALUES (?, ?, ?, 'manual', ?)")
                .params(id, LocalDate.parse(b.asOf()).toString(), v, need(b.clientRequestId(), "clientRequestId")).update();
        return get(userId, id, null, null);
    }

    /** A contribution paid in cash (or from an account that is not imported). */
    public HoldingDetail contribute(long userId, long id, ContributionRequest b) {
        requireOwn(userId, id);
        Long paise = Money.parse(b.amount());
        if (paise == null || paise <= 0) throw new IllegalArgumentException("amount must be greater than zero");
        Long acct = b.accountId() == null || b.accountId().isBlank() ? cashAccountId(userId) : Long.valueOf(b.accountId().trim());
        if (jdbc.sql("SELECT COUNT(*) FROM accounts WHERE id = ? AND user_id = ?").params(acct, userId).query(Long.class).single() == 0)
            throw new ImportException(404, "Account not found");
        jdbc.sql("INSERT OR IGNORE INTO transactions (account_id, source, txn_date, amount_paise, direction, channel, txn_type, investment_id, description, client_request_id) " +
                 "VALUES (?, 'manual', ?, ?, 'debit', 'CASH', 'investment', ?, ?, ?)")
                .params(acct, LocalDate.parse(b.date()).toString(), paise, id, b.description(), need(b.clientRequestId(), "clientRequestId")).update();
        return get(userId, id, null, null);
    }

    private static String need(String v, String k) {
        if (v == null || v.isBlank()) throw new IllegalArgumentException(k + " is required");
        return v.trim();
    }
    private static String blankNull(String s) { return s == null || s.isBlank() ? null : s; }

    private long cashAccountId(long userId) {
        return jdbc.sql("SELECT id FROM accounts WHERE kind = 'cash' AND user_id = ?").param(userId).query(Long.class).single();
    }
}
