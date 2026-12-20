package com.mihir.expenses.ppf;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;
import org.springframework.lang.Nullable;

/** The shapes the PPF endpoints return (the import preview shapes live in ImportViews). Field names are the JSON names. */
public final class PpfViews {
    private PpfViews() {}

    /** The answer to linking, unlinking or re-matching one PPF row. */
    public record PpfOk(boolean ok) {}

    /** The bank row a PPF ledger row is linked to. deletedAt is always null here (a deleted row counts as not linked). */
    public record PpfBankTxn(long id, String txnDate, long amountPaise, String txnType, @Nullable Long investmentId, @Nullable String deletedAt,
                             @Nullable String description, String account) {}

    /** A bank row that could be the other side of a PPF row. score orders them, best first. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PpfCandidate(long id, String txnDate, long amountPaise, String direction, String txnType, @Nullable Long investmentId,
                               @Nullable String transferGroupId, @Nullable String bankRef, @Nullable String description, String account, @Nullable String institution,
                               @Nullable String accountLast4, boolean refMatch, boolean linkedToHolding, boolean sameAccount, long daysApart, long score) {}

    /**
     * One row of the PPF ledger. status is matched / needs_link / choose / no_bank_row / bank_not_imported for deposits and withdrawals, and null for
     * interest. bankTxn and expectTxnType are set when a bank row is linked; candidates when the choice is open.
     */
    public record PpfLedgerRow(long id, String date, String kind, String direction, long amountPaise, long balanceAfterPaise, @Nullable String description,
                               @Nullable String sourceChannel, @Nullable String sourceBank, @Nullable String sourceAccountLast4, @Nullable String matchMethod,
                               boolean matchLocked, @Nullable PpfBankTxn bankTxn, @Nullable String expectTxnType, @Nullable List<PpfCandidate> candidates,
                               @Nullable String status) {}

    /** A bank row linked to the holding that no PPF row accounts for. status is after_statement or no_ppf_row. */
    public record PpfBankOnlyRow(long id, String txnDate, long amountPaise, String direction, String txnType, @Nullable String description, String account,
                                 String status) {}

    /**
     * The PPF view of one holding. When the holding has no ledger yet (or no committed statement), only hasLedger (false) is meaningful and the other
     * fields are null.
     */
    public record PpfView(boolean hasLedger, @Nullable String asOf, @Nullable Long interestRateBps, @Nullable PpfMath.Summary summary,
                          @Nullable List<PpfLedgerRow> ledger, @Nullable List<PpfBankOnlyRow> bankOnly, @Nullable Map<String, Integer> counts) {}
}
