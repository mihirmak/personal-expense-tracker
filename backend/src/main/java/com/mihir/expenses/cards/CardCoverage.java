package com.mihir.expenses.cards;

/**
 * SQL fragments (transactions aliased as {@code t}) for the one rule that keeps card money from being counted twice:
 * the part of a savings-account payment that is linked to an imported card statement is already in the statement's
 * itemised rows, so it counts as nothing itself (not spend, not invested). Only the uncovered part of a card-bill payment
 * still stands in for spend, exactly as before card statements were imported.
 */
public final class CardCoverage {
    private CardCoverage() {}

    /** Paise of this transaction linked to card statements (0 when none). */
    public static final String COVERED = "COALESCE((SELECT SUM(b.amount_paise) FROM card_bill_payments b WHERE b.payment_txn_id = t.id), 0)";

    /** True for every row except a debit that has card-statement links. */
    public static final String NOT_COVERED_DEBIT = "NOT (t.direction = 'debit' AND " + COVERED + " > 0)";

    /** Paise of a card-bill payment that no imported statement accounts for. */
    public static final String UNCOVERED = "(t.amount_paise - " + COVERED + ")";
}
