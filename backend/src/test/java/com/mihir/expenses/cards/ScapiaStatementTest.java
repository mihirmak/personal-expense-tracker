package com.mihir.expenses.cards;

import static org.assertj.core.api.Assertions.assertThat;

import com.mihir.expenses.importers.excel.CardXlsParser;
import com.mihir.expenses.importers.pdf.PdfPage;
import com.mihir.expenses.importers.pdf.ScapiaCardPdfParser;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Scapia PDF parser on made-up glyphs laid out like the real statement (never a real one), and payee recognition. */
class ScapiaStatementTest {

    /** One glyph per letter, 5pt wide; a space is only a 2.5pt gap, as in the real PDF. */
    private static void text(List<PdfPage.Glyph> out, float x, float baseline, String s) {
        for (char c : s.toCharArray()) {
            if (c == ' ') { x += 2.5f; continue; }
            out.add(new PdfPage.Glyph(x, x + 5, baseline, 9, String.valueOf(c)));
            x += 5;
        }
    }

    private static PdfPage page(Object... xBaselineText) {
        List<PdfPage.Glyph> g = new ArrayList<>();
        for (int i = 0; i < xBaselineText.length; i += 3)
            text(g, ((Number) xBaselineText[i]).floatValue(), ((Number) xBaselineText[i + 1]).floatValue(), (String) xBaselineText[i + 2]);
        return new PdfPage(595, 842, g, List.of());
    }

    @Test void readsSummaryAndRows() {
        PdfPage summary = page(
                20, 80, "XXXXXXXXXXXX1111 XXXXXXXXXXXX2222",
                16, 130, "Total Due Minimum Due",
                16, 150, "₹250.00 ₹12.50",
                263, 170, "Previous balance", 420, 170, "₹1,000.00",
                263, 190, "Payments and refunds", 420, 190, "-₹1,000.00",
                263, 210, "Transactions", 420, 210, "+₹250.00",
                263, 230, "Cash withdrawal", 420, 230, "+₹0.00",
                263, 250, "Fees and interest", 420, 250, "+₹0.00",
                263, 270, "New balance", 420, 270, "₹250.00",
                16, 300, "Statement Date Due Date",
                16, 315, "25 Nov 2026 13 Dec 2026",
                28, 330, "Available Limit Total Limit",
                28, 345, "₹900.00 ₹4,000.00",
                16, 800, "scapia");
        PdfPage rows = page(
                88, 180, "25-10-2026 · 18:31 Corner Tea Shop", 430, 180, "₹250.00", 530, 180, "12",
                88, 220, "06-11-2026 · 21:03 Bill payment", 430, 220, "+₹1,000.00",
                370, 223, "Payment");
        ScapiaCardPdfParser parser = new ScapiaCardPdfParser();
        assertThat(parser.supports(List.of(summary, rows))).isTrue();
        CardXlsParser.Statement st = parser.parse(List.of(summary, rows));
        assertThat(st.last4).isEqualTo("1111");
        assertThat(st.statementDate.toString()).isEqualTo("2026-11-25");
        assertThat(st.dueDate.toString()).isEqualTo("2026-12-13");
        assertThat(st.openingPaise).isEqualTo(100000L);
        assertThat(st.creditsPaise).isEqualTo(100000L);
        assertThat(st.purchasesPaise).isEqualTo(25000L);
        assertThat(st.totalDuePaise).isEqualTo(25000L);
        assertThat(st.minDuePaise).isEqualTo(1250L);
        assertThat(st.creditLimitPaise).isEqualTo(400000L);
        assertThat(st.rows).hasSize(2);
        assertThat(st.rows.get(0).description).isEqualTo("Corner Tea Shop");
        assertThat(st.rows.get(0).amountPaise).isEqualTo(25000L);
        assertThat(st.rows.get(1).direction).isEqualTo("credit");
    }

    /** 2025 statements: "22 Jul 2025" dates and a wide gap between the time and the merchant. */
    @Test void readsTheOlderRowLayout() {
        PdfPage summary = page(
                20, 80, "XXXXXXXXXXXX1111",
                16, 130, "Total Due Minimum Due",
                16, 150, "₹250.00 ₹12.50",
                263, 170, "Previous balance", 420, 170, "₹0.00",
                263, 190, "Payments and Refunds", 420, 190, "- ₹0.00",
                263, 210, "Transactions", 420, 210, "+ ₹250.00",
                263, 230, "Cash Withdrawals", 420, 230, "+ ₹0.00",
                263, 250, "Fees and Interest", 420, 250, "+ ₹0.00",
                263, 270, "New Balance", 420, 270, "₹250.00",
                16, 300, "Statement Date Due Date",
                16, 315, "25 Jul 2025 12 Aug 2025",
                28, 330, "Available limit Total limit",
                28, 345, "₹900.00 ₹4,000.00",
                16, 800, "scapia");
        PdfPage rows = page(
                81, 180, "22 Jul 2025 · 09:15", 210, 180, "Corner Tea Shop", 450, 180, "₹250.00");
        CardXlsParser.Statement st = new ScapiaCardPdfParser().parse(List.of(summary, rows));
        assertThat(st.rows).hasSize(1);
        assertThat(st.rows.get(0).date.toString()).isEqualTo("2025-07-22");
        assertThat(st.rows.get(0).description).isEqualTo("Corner Tea Shop");
        assertThat(st.rows.get(0).amountPaise).isEqualTo(25000L);
    }

    @Test void scapiaPaymentsAreRecognisedByPayee() {
        assertThat(CardPaymentMatcher.paysCard("UPI-SCAPIA-*******BDPG@KOTAKPAY-KKBK0JPUPIA-1-PAY", "SCAPIA", "1111")).isTrue();
        assertThat(CardPaymentMatcher.paysCard("UPI-SCAPIA TECHNOLOGY PR-X.RZP@RXAXIS-1-UPI", "SCAPIA", "1111")).isTrue();
        assertThat(CardPaymentMatcher.paysCard("UPI-THE FEDERAL BANK LIM-THEFEDERALBANKL1.RZP@AXISBANK-1", "SCAPIA", "1111")).isTrue();
        // a normal UPI payment made through the Scapia app is not a bill payment
        assertThat(CardPaymentMatcher.paysCard("UPI-SOME SHOP-SHOP@YBL-1-PAID VIA SCAPIA PA", "SCAPIA", "1111")).isFalse();
        // HDFC cards still go by the masked number only
        assertThat(CardPaymentMatcher.paysCard("IB BILLPAY DR-HDFC92-411111XXXXXX1234", "HDFC", "1234")).isTrue();
        assertThat(CardPaymentMatcher.paysCard("UPI-SCAPIA-X-PAY", "HDFC", "1234")).isFalse();
    }
}
