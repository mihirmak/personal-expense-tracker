package com.mihir.expenses.ppf;

import com.mihir.expenses.importers.ParsedStatement;
import java.time.LocalDate;
import java.util.List;

/**
 * A parsed PPF account statement. {@code statement} carries the summary totals and the rows (oldest first) in the
 * shape {@link com.mihir.expenses.importers.StatementValidator} checks; {@code entries} are the same rows with their
 * PPF meaning (deposit / interest / ...) and where each deposit came from.
 */
public record PpfStatement(
        String accountNumber, LocalDate statementDate, LocalDate openDate, Long interestRateBps,
        Long clearBalancePaise, ParsedStatement statement, List<Entry> entries) {

    /** One ledger row. Amount is always positive. */
    public record Entry(LocalDate date, String kind, String direction, long amountPaise, long balanceAfterPaise,
                        String rawDescription, String bankRef,
                        String sourceChannel, String sourceRef, String sourceBank, String sourceAccountLast4) {}
}
