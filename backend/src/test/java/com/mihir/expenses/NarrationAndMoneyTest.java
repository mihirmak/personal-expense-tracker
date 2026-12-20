package com.mihir.expenses;

import static org.assertj.core.api.Assertions.assertThat;

import com.mihir.expenses.importers.*;
import com.mihir.expenses.importers.narration.*;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class NarrationAndMoneyTest {
    @Test void moneyParsing() {
        assertThat(Money.parse("2,15,287.31CR")).isEqualTo(21528731L);
        assertThat(Money.parse("692,335.65")).isEqualTo(69233565L);
        assertThat(Money.parse("-")).isNull();
        assertThat(Money.fromDouble(29.1)).isEqualTo(2910L);
    }

    @Test void hdfcUpiWithMaskedVpaContainingDash() {
        var n = HdfcNarrationParser.parse("UPI-K SHARMA-****59-1@OKHDFCBANK-CNRB0000033-667156448149-OCT 26 RENT", "0000667156448149");
        assertThat(n.channel()).isEqualTo("UPI");
        assertThat(n.counterpartyName()).isEqualTo("K SHARMA");
        assertThat(n.counterpartyVpa()).isEqualTo("****59-1@OKHDFCBANK");
        assertThat(n.upiRrn()).isEqualTo("667156448149");
        assertThat(n.upiNote()).isEqualTo("OCT 26 RENT");
    }

    @Test void hdfcOtherChannels() {
        assertThat(HdfcNarrationParser.parse("UPI-AUTOPAY-GOOGLE CLOUD-GOOGLECLOUD@OKAXIS-UTIB0000553-123456789012-RECURRINGTXN", "0000123456789012").channel()).isEqualTo("UPI_AUTOPAY");
        var fd = HdfcNarrationParser.parse("FD THROUGH MOBILE-50301234567890:MIHIR", "x");
        assertThat(fd.channel()).isEqualTo("FD");
        assertThat(fd.externalRef()).isEqualTo("50301234567890");
        assertThat(HdfcNarrationParser.parse("ACH C- PREMIER ENERGIES LTD-ABC123456", "r").counterpartyName()).isEqualTo("PREMIER ENERGIES LTD");
        assertThat(HdfcNarrationParser.parse("something unknown", "").channel()).isEqualTo("OTHER");
    }

    @Test void sbiJoinsHardLineBreaksWithoutSeparator() {
        String raw = "WDL TFR UPI/DR/632116728870/Apple Se/HDFC/billdeskpg/AP\n PL 0098765432105 AT 01234 BRANCH";
        var n = SbiNarrationParser.parse(raw, "-");
        assertThat(n.upiNote()).isEqualTo("APPL");
        assertThat(n.bankRef()).isEqualTo("0098765432105");
        assertThat(n.upiRrn()).isEqualTo("632116728870");
    }

    @Test void sbiFamilyTransfer() {
        var n = SbiNarrationParser.parse("WDL TFR SBIY12345678/M/Transfer to Family or 12345678901 OF SOMEONE NAME 0097690162100 AT 0123 X", "");
        assertThat(n.channel()).isEqualTo("YONO_TRF");
        assertThat(n.counterpartyName()).isEqualTo("SOMEONE NAME");
        assertThat(n.bankRef()).isEqualTo("SBIY12345678");
    }

    @Test void sameTransactionFromAnyFormatGetsTheSameDedupeKey() {
        ParsedRow pdf = row("WDL TFR UPI/DR/1/x\nPL", LocalDate.of(2026, 11, 3));
        ParsedRow xls = row("WDL TFR UPI/DR/1/xPL", LocalDate.of(2026, 11, 4)); // different wrapping, different date column
        assertThat(DedupeKeys.of(1, pdf)).isEqualTo(DedupeKeys.of(1, xls));
        assertThat(DedupeKeys.of(1, pdf)).isNotEqualTo(DedupeKeys.of(2, pdf));
    }

    @Test void narrationFingerprintIgnoresWrappingAndCaseButNotContent() {
        assertThat(DedupeKeys.narrationFingerprint("WDL TFR UPI/DR/1/x\nPL")).isEqualTo(DedupeKeys.narrationFingerprint("wdl tfr upi/dr/1/xPL"));
        assertThat(DedupeKeys.narrationFingerprint("UPI/DR/1/SWIGGY")).isNotEqualTo(DedupeKeys.narrationFingerprint("UPI/DR/1/ZOMATO"));
        assertThat(DedupeKeys.narrationFingerprint(null)).isEmpty();
    }

    @Test void narrationSeparatesTransactionsForNonHdfcBanksOnly() {
        ParsedRow a = row("TO TRANSFER-UPI/DR/1/SWIGGY", LocalDate.of(2026, 11, 3));
        ParsedRow b = row("TO TRANSFER-UPI/DR/2/ZOMATO", LocalDate.of(2026, 11, 3));
        assertThat(DedupeKeys.of(1, a, DedupeKeys.narrationFor("SBI", a.rawDescription())))
                .isNotEqualTo(DedupeKeys.of(1, b, DedupeKeys.narrationFor("SBI", b.rawDescription())));
        assertThat(DedupeKeys.of(1, a, DedupeKeys.narrationFor("HDFC", a.rawDescription())))
                .isEqualTo(DedupeKeys.of(1, b, DedupeKeys.narrationFor("HDFC", b.rawDescription())));
    }

    private static ParsedRow row(String raw, LocalDate d) {
        return new ParsedRow(d, null, 3000, "debit", 1000, raw, "0098765432105", "UPI", null, null, null, null, null, false, null);
    }
}
