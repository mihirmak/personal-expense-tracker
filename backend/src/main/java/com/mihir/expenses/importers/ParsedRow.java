package com.mihir.expenses.importers;

import java.time.LocalDate;

/** One statement line as emitted by every bank/format parser. Amount is always positive. */
public record ParsedRow(
        LocalDate txnDate, LocalDate valueDate,
        long amountPaise, String direction, long balanceAfterPaise,
        String rawDescription, String bankRef, String channel,
        String upiRrn, String counterpartyName, String counterpartyVpa,
        String counterpartyBankIfsc, String upiNote, boolean recurring,
        String externalRef) {

    public ParsedRow withNarration(Narration n) {
        return new ParsedRow(txnDate, valueDate, amountPaise, direction, balanceAfterPaise, rawDescription,
                n.bankRef() != null ? n.bankRef() : bankRef, n.channel(), n.upiRrn(), n.counterpartyName(),
                n.counterpartyVpa(), n.ifsc(), n.upiNote(), n.recurring(), n.externalRef());
    }

    public record Narration(String channel, String bankRef, String upiRrn, String counterpartyName,
                            String counterpartyVpa, String ifsc, String upiNote, boolean recurring,
                            String externalRef) {
        public static Narration other() {
            return new Narration("OTHER", null, null, null, null, null, null, false, null);
        }
    }
}
