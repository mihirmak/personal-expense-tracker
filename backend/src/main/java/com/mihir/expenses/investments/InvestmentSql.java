package com.mihir.expenses.investments;

import com.mihir.expenses.classify.RedemptionPairing;
import java.util.Map;

/**
 * SQL for the Investments page. Every transaction rule (what counts as invested / redeemed / returns, the principal and gain of a
 * redemption, card-statement coverage) comes from the view {@code v_holding_txn} (V24, built on the same base as Money flow and
 * Reports), so this class only decides how a holding adds them up. Pure strings: no Spring, easy to inspect in tests.
 */
final class InvestmentSql {
    private InvestmentSql() {}

    /** The principal part of a redemption (the whole amount for anything else), and what a row adds to returns. */
    static final String PRINCIPAL = "t.principal_paise";
    static final String RETURN_AMOUNT = "t.return_amount_paise";

    // A PPF holding with an imported statement takes its numbers from the PPF ledger (ppf_entries): deposits, withdrawals and
    // interest as the PPF account itself records them, including years before any bank statement was imported. Bank rows
    // linked to it are only used for reconciliation, except those dated after the latest PPF statement (not in the ledger yet).
    static final String HAS_LEDGER = "EXISTS (SELECT 1 FROM ppf_entries pe WHERE pe.investment_id = i.id)";
    static final String LEDGER_TO = "(SELECT MAX(COALESCE(p.statement_date, p.period_to)) FROM ppf_imports p WHERE p.investment_id = i.id AND p.status = 'committed')";

    static String ledgerSum(String kinds, boolean ranged) {
        return "COALESCE((SELECT SUM(pe.amount_paise) FROM ppf_entries pe WHERE pe.investment_id = i.id AND pe.kind IN (" + kinds + ")" +
               (ranged ? " AND pe.entry_date BETWEEN :from AND :to" : "") + "), 0)";
    }

    /** Bank rows on the holding matching {@code filter}; with {@code pendingOnly}, only those the PPF ledger does not cover yet. */
    static String bankSum(String filter, boolean ranged, boolean pendingOnly) {
        return bankSum("t.amount_paise", filter, ranged, pendingOnly);
    }

    static String bankSum(String amount, String filter, boolean ranged, boolean pendingOnly) {
        return "COALESCE((SELECT SUM(" + amount + ") FROM v_holding_txn t WHERE t.investment_id = i.id AND " + filter +
               ""+ (ranged ? " AND t.txn_date BETWEEN :from AND :to" : "") +
               (pendingOnly ? " AND substr(t.txn_date, 1, 10) > " + LEDGER_TO + " AND NOT EXISTS (SELECT 1 FROM ppf_entries pm WHERE pm.matched_txn_id = t.id)" : "") + "), 0)";
    }

    // a payment linked to a card statement is already itemised on the card rows: those carry the investment, not the payment
    static final String INVESTED_F = "t.h_invested = 1";
    static final String REDEEMED_F = "t.h_redeemed = 1";
    static final String RETURNS_F = "t.h_returns = 1";

    /** Principal of this holding already repaid by paired redemptions. */
    static final String REPAID = "COALESCE((SELECT SUM(p.principal_paise) FROM valid_redemption_pairs p WHERE p.investment_id = i.id), 0)";

    /** Redeemed as of :to: principal has been repaid and none of what was invested by then is outstanding. */
    static final String REPAID_BY_TO = "COALESCE((SELECT SUM(p.principal_paise) FROM valid_redemption_pairs p " +
        "JOIN transactions r ON r.id = p.redemption_txn_id LEFT JOIN transactions e ON e.id = p.investment_txn_id " +
        "WHERE p.investment_id = i.id AND r.txn_date <= :to AND (e.id IS NULL OR e.txn_date <= :to)), 0)";
    static final String FULLY_REDEEMED = "(" + REPAID_BY_TO + " > 0 AND " + REPAID_BY_TO + " >= i.opening_invested_paise + " +
        "COALESCE((SELECT SUM(amount_paise) FROM v_holding_txn t WHERE t.investment_id = i.id AND " + INVESTED_F +
        " AND t.txn_date <= :to), 0))";

    /** Amounts are restricted to :from..:to (use 0000-01-01 / 9999-12-31 for "all time"); the opening balance counts only if the holding was opened in range. */
    static final String LIST = "SELECT i.id, i.kind, i.institution, i.name, i.external_ref_last4 AS refLast4, i.opened_on AS openedOn, " +
        "i.interest_rate_bps AS interestRateBps, i.maturity_date AS maturityDate, i.maturity_amount_paise AS maturityAmountPaise, i.status, i.source, " +
        "CASE WHEN " + HAS_LEDGER + " THEN 1 ELSE 0 END AS hasLedger, " +
        "CASE WHEN " + HAS_LEDGER + " THEN " + ledgerSum("'deposit'", true) + " + " + bankSum(INVESTED_F, true, true) +
        " ELSE CASE WHEN :ranged = 0 OR i.opened_on BETWEEN :from AND :to THEN i.opening_invested_paise ELSE 0 END + " + bankSum(INVESTED_F, true, false) +
        // all time: what is still invested. A date range keeps what was put in during it, redeemed since or not.
        " END - CASE WHEN :ranged = 0 THEN " + REPAID + " ELSE 0 END AS investedPaise, " +
        // PPF interest is credited inside the PPF account: a return on the holding, never income in the money flow
        bankSum(RETURN_AMOUNT, RETURNS_F, true, false) + " + " + ledgerSum("'interest'", true) + " AS returnsPaise, " +
        "CASE WHEN " + HAS_LEDGER + " THEN " + ledgerSum("'withdrawal'", true) + " + " + bankSum(REDEEMED_F, true, true) +
        " ELSE " + bankSum(PRINCIPAL, REDEEMED_F, true, false) + " END AS redeemedPaise, " +
        "CASE WHEN " + HAS_LEDGER + " THEN " + ledgerSum("'deposit'", false) + " + " + bankSum(INVESTED_F, false, true) +
        " ELSE i.opening_invested_paise + " + bankSum(INVESTED_F, false, false) + " END AS principalPaise, " +
        "CASE WHEN " + HAS_LEDGER + " THEN (SELECT MIN(pe.entry_date) FROM ppf_entries pe WHERE pe.investment_id = i.id AND pe.kind = 'deposit') " +
        "ELSE COALESCE((SELECT MIN(txn_date) FROM v_holding_txn t WHERE t.investment_id = i.id AND " + INVESTED_F + "), i.opened_on) END AS startDate, " +
        "CASE WHEN " + FULLY_REDEEMED + " THEN NULL ELSE (SELECT value_paise FROM investment_valuations v WHERE v.investment_id = i.id AND v.as_of_date <= :to ORDER BY as_of_date DESC, id DESC LIMIT 1) END AS latestValuePaise, " +
        "CASE WHEN " + FULLY_REDEEMED + " THEN 1 ELSE 0 END AS fullyRedeemed, " +
        "CASE WHEN " + RedemptionPairing.ELIGIBLE + " THEN (SELECT COUNT(*) FROM v_holding_txn t WHERE t.investment_id = i.id AND " + REDEEMED_F +
        " AND t.id NOT IN (SELECT redemption_txn_id FROM valid_redemption_pairs)) ELSE 0 END AS unpairedCount, " +
        "(SELECT as_of_date FROM investment_valuations v WHERE v.investment_id = i.id AND v.as_of_date <= :to ORDER BY as_of_date DESC, id DESC LIMIT 1) AS latestValueDate " +
        "FROM investments i";

    /** Same filters as the LIST sums above, so each drill-down adds up to the amount shown in its cell. */
    static final Map<String, String> CELL_FILTERS = Map.of(
            "invested", INVESTED_F,
            "redeemed", REDEEMED_F,
            "returns", RETURNS_F,
            "net", "(" + INVESTED_F + " OR " + REDEEMED_F + ")");

    /** The amount a drill-down row shows: the portion this cell counts. Alias {@code t} is v_holding_txn. */
    static String cellAmount(String kind, boolean ranged, boolean ledger) {
        return switch (kind) {
            case "returns" -> RETURN_AMOUNT;
            // to date, "invested" shows what is still invested
            case "invested" -> ranged || ledger ? "t.amount_paise" :
                    "t.amount_paise - COALESCE((SELECT SUM(p.principal_paise) FROM valid_redemption_pairs p WHERE p.investment_txn_id = t.id), 0)";
            default -> ledger ? "t.amount_paise" : PRINCIPAL;
        };
    }

    /** Bank rows the PPF ledger does not cover yet: dated after the latest committed PPF statement and not matched to a ledger entry. */
    static String uncoveredByLedger(String filter) {
        return "(" + filter + ") AND substr(t.txn_date, 1, 10) > (SELECT MAX(COALESCE(p.statement_date, p.period_to)) FROM ppf_imports p " +
               "WHERE p.investment_id = t.investment_id AND p.status = 'committed') AND NOT EXISTS (SELECT 1 FROM ppf_entries pm WHERE pm.matched_txn_id = t.id)";
    }

    /** The drill-down row query for one holding; {@code filter} and {@code amount} come from the helpers above. */
    static String cellRows(String amount, String filter) {
        return "SELECT t.id, t.txn_date AS txnDate, a.display_name AS account, t.txn_type AS txnType, t.direction, " + amount + " AS amountPaise, " +
               "CASE WHEN t.direction = 'credit' AND :kind = 'net' THEN -1 ELSE 1 END * (" + amount + ") AS netPaise, " +
               "COALESCE(x.counterparty_name, x.description, x.raw_description) AS description, c.name AS category, NULL AS asOf, NULL AS valuePaise, NULL AS source " +
               "FROM v_holding_txn t JOIN transactions x ON x.id = t.id JOIN accounts a ON a.id = t.account_id LEFT JOIN categories c ON c.id = x.category_id " +
               "WHERE t.investment_id = :id AND t.txn_date BETWEEN :from AND :to AND (" + filter + ") ORDER BY t.txn_date DESC, t.id DESC";
    }
}
