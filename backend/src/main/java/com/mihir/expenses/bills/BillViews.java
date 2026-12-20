package com.mihir.expenses.bills;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;
import org.springframework.lang.Nullable;

/** The shapes the Bills endpoints return. Field names are the JSON names; money is integer paise; dates are ISO strings. */
public final class BillViews {
    private BillViews() {}

    /** A bill as stored, with its receiver's name and the account it is paid from. */
    public record BillRow(long id, long receiverId, String receiverName, String name, String frequency, @Nullable Integer dueDay, @Nullable Integer anchorMonth,
                          @Nullable Integer dueMonthOffset, @Nullable Long expectedPaise, @Nullable Integer tolerancePct, @Nullable Long payFromAccountId,
                          @Nullable String payFromAccount, @Nullable String startsOn, String status, @Nullable String notes, String createdAt) {}

    /** One billing period: state is paid, partial, due, overdue or not_imported. */
    public record BillPeriodView(String period, String label, String dueDate, long paidPaise, String state) {}

    /** The next payment due. For a bill with a schedule it is a period (period, label, paidPaise, state set); for an irregular bill only dueDate and estimated. */
    public record BillNextDue(@Nullable String period, @Nullable String label, String dueDate, @Nullable Long paidPaise, @Nullable String state,
                              @Nullable Boolean estimated) {}

    public record BillLastPaid(String date, long amountPaise) {}

    /**
     * A bill on the overview. state is the worst state of its periods, or closed / paused / irregular. periods, nextDue and missed are set for a bill with a
     * schedule; typicalGapDays and an estimated nextDue for an irregular one.
     */
    public record BillListItem(@JsonUnwrapped BillRow bill, @Nullable BillLastPaid lastPaid, int paymentsCount, long paid12mPaise,
                               @Nullable List<BillPeriodView> periods, @Nullable BillNextDue nextDue, @Nullable List<String> missed, String state,
                               @Nullable Long typicalGapDays) {}

    public record BillsSummary(long dueThisMonthPaise, long paidThisMonthPaise, int overdueCount, long overduePaise, long upcoming30Paise) {}

    /** A way to recognise a receiver's payments: kind is counterparty, vpa or text; label is the payee's name for a counterparty hint. */
    public record BillHintView(long id, long receiverId, String kind, String value, @Nullable String label) {}

    public record BillReceiverView(long id, String name, @Nullable String notes, long billCount, List<BillHintView> hints) {}

    /** Every bill, the receivers, this month's totals, and how many payments need a decision. */
    public record BillsOverview(String today, @Nullable String lastDataDate, BillsSummary summary, int reviewCount, List<BillListItem> bills,
                                List<BillReceiverView> receivers) {}

    /** A transaction linked to a bill: amountPaise is the part that pays this bill, txnAmountPaise the whole payment. */
    public record BillPaymentView(long txnId, @Nullable String period, long amountPaise, String method, String txnDate, long txnAmountPaise, String account,
                                  @Nullable String channel, @Nullable String payee, @Nullable String description, @Nullable String rawDescription, long sharedWith) {}

    /** Where a transaction is linked to a bill. */
    public record BillLink(long billId, String billName, @Nullable String period, long amountPaise, String method) {}

    /** A transaction as the Bills tab shows it, with where it is linked already. */
    public record BillTxn(long id, String txnDate, long amountPaise, String account, @Nullable String channel, String txnType, @Nullable String payee,
                          @Nullable String description, @Nullable String rawDescription, boolean ignored, List<BillLink> linkedTo) {}

    /** A payment to the bill's receiver that is not linked to the bill. */
    public record BillCandidate(@JsonUnwrapped BillTxn txn, @Nullable String suggestedPeriod) {}

    /** One bill with every period since it started, its payments, and payments to its receiver that are not linked to it. */
    public record BillDetail(@JsonUnwrapped BillRow bill, List<BillPeriodView> periods, List<BillPaymentView> payments, List<BillCandidate> candidates,
                             @Nullable BillReceiverView receiver) {}

    public record BillReviewReceiver(long id, String name) {}

    /** A bill a payment could be linked to. expectedPaise and suggestedPeriod are null for the bills offered when several receivers fit. */
    public record BillReviewOption(long id, String name, @Nullable Long expectedPaise, @Nullable String suggestedPeriod) {}

    /** A payment that automatic matching could not tie to a bill, and why. */
    public record BillReviewItem(@JsonUnwrapped BillTxn txn, String reason, List<BillReviewReceiver> receivers, List<BillReviewOption> options) {}

    /** A payee that looks like a bill, with a guessed schedule. */
    public record BillDiscovery(@Nullable String name, @Nullable Long counterpartyId, int payments, int months, String lastDate, long typicalPaise,
                                boolean steadyAmount, String frequency, int dueDay, int anchorMonth, int dueMonthOffset) {}

    /** A payee in the user's debits, for picking a receiver's counterparty hint. */
    public record BillPayee(long id, String name, long payments, @Nullable String lastDate) {}

    /** The id of a bill, receiver or hint that was deleted. */
    public record BillDeleted(long deleted) {}

    public record BillMatchResult(int reviewCount) {}
}
