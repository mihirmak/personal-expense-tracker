package com.mihir.expenses.cards;

import static org.assertj.core.api.Assertions.assertThat;

import com.mihir.expenses.importers.excel.CardXlsParser;
import com.mihir.expenses.importers.pdf.IciciCardPdfParser;
import java.util.List;
import org.junit.jupiter.api.Test;

/** ICICI parser on OCR text laid out like Tesseract's output for real statements (names and addresses left out). */
class IciciStatementTest {
    private final IciciCardPdfParser parser = new IciciCardPdfParser();

    private static String page(String period, String due, String summary, String rows) {
        return "CREDIT CARD STATEMENT Sapphiro\nPAYMENT DUE DATE e@ To update mobile number\n" + due + "\n"
                + "Statement period : " + period + "\n"
                + "Total Amount due Previous Balance Purchases / Charges Cash Advances Payments / Credits\n" + summary + "\n"
                + "Credit Limit (Including cash) Available Credit (Including cash) Cash Limit Available Cash\n"
                + "%5,00,000.00 %4,99,391.00 20,000.00 20.00\n"
                + "Date SerNo. Transaction Details Reward Intl.* Amount (in?)\n" + rows;
    }

    @Test void singleCardStatement() {
        CardXlsParser.Statement st = parser.parseText(List.of(page(
                "October 16, 2025 to November 15, 2025", "December 3, 2025",
                "%609.00 i=) ° © °\n%839.36 %609.00 0.00 %839.36",
                "4000XXXXXXXX1111\n18/10/2025 12188238207 CLICK TO PAY PAYMENT RECEIVED (0) 839.36 CR\n"
                        + "01/11/2025 12258913547 RAZORPAY*Swiggy Bangalore IN 12 609.00\n")));
        assertThat(st.last4).isEqualTo("1111");
        assertThat(st.statementDate.toString()).isEqualTo("2025-11-15");
        assertThat(st.dueDate.toString()).isEqualTo("2025-12-03");
        assertThat(st.openingPaise).isEqualTo(83936L);
        assertThat(st.creditsPaise).isEqualTo(83936L);
        assertThat(st.purchasesPaise).isEqualTo(60900L);
        assertThat(st.totalDuePaise).isEqualTo(60900L);
        assertThat(st.creditLimitPaise).isEqualTo(50000000L);
        assertThat(st.rows).hasSize(2);
        assertThat(st.rows.get(0).direction).isEqualTo("credit");
        assertThat(st.rows.get(1).amountPaise).isEqualTo(60900L);
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }

    @Test void twoCardsOnePayment() {
        CardXlsParser.Statement st = parser.parseText(List.of(page(
                "November 16, 2025 to December 15, 2025", "January 2, 2026",
                "%0.00 = %609.00 %635.70 %0.00 %1,244.70",
                "4000XXXXXXXX1111\n16/11/2025 12350148450 CLICK TO PAY PAYMENT RECEIVED (0) 609.00 CR\n"
                        + "14/12/2025 12513428904 CLICK TO PAY PAYMENT RECEIVED (0) 635.70 CR\n"
                        + "5100XXXXXXXX2222\n29/11/2025 12422531064 BOOKMYSHOW MUMBAI IN 12 635.70\n")));
        assertThat(st.last4).isEqualTo("1111");
        assertThat(st.rows).hasSize(3);
        assertThat(st.rows.get(2).cardholder).isEqualTo("••2222");
        assertThat(st.rows.get(0).cardholder).isEmpty();
        assertThat(st.totalDuePaise).isZero();
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }

    @Test void creditBalanceCarriesForward() {   // total due misread by OCR (2719.00) must not matter; opening 581.00 CR
        CardXlsParser.Statement st = parser.parseText(List.of(page(
                "October 16, 2026 to November 15, 2026", "December 3, 2026",
                "2719.00 i=) ° © °\n%581.00 CR 1,300.00 0.00 0.00",
                "4000XXXXXXXX1111\n25/10/2026 14440502077 Razorpay*Sample Shop Ernakulam IN 26 1,300.00\n")));
        assertThat(st.openingPaise).isEqualTo(-58100L);
        assertThat(st.totalDuePaise).isEqualTo(71900L);
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }

    @Test void bannerTextBeforeCardAndRows() {   // OCR of a page with a promo banner beside the table
        CardXlsParser.Statement st = parser.parseText(List.of(page(
                "September 16, 2026 to October 15, 2026", "November 2, 2026",
                "581.00 CR\n%581.00 %0.00 0.00 %1,162.00",
                "Ficict Bank 4000XXXXXXXX1111\ncn ae > 19/09/2026 14207923610 CLICK TO PAY PAYMENT RECEIVED 0 581.00 CR\n"
                        + ": A I 5100XXXXXXXX2222\n* 24/09/2026 14227092427 BBPS Payment received (0) 581.00 CR\n")));
        assertThat(st.rows).hasSize(2);
        assertThat(st.rows.get(1).cardholder).isEqualTo("••2222");
        assertThat(st.totalDuePaise).isEqualTo(-58100L);
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }

    @Test void rupeeSignReadAsDigit() {   // OCR read "₹581.00 CR ₹1,300.00 ₹0.00 ₹0.00" as "2581.00 CR 21,300.00 20.00 20.00"
        CardXlsParser.Statement st = parser.parseText(List.of(page(
                "October 16, 2026 to November 15, 2026", "December 3, 2026",
                "2719.00\n2581.00 CR 21,300.00 20.00 20.00\n",
                "4000XXXXXXXX1111\n25/10/2026 14440502077 Razorpay*Sample Shop Ernakulam IN 26 1300.00\n")));
        assertThat(st.openingPaise).isEqualTo(-58100L);
        assertThat(st.creditsPaise).isEqualTo(0L);
        assertThat(st.totalDuePaise).isEqualTo(71900L);
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }
}
