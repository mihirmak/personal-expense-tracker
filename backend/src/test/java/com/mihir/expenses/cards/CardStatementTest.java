package com.mihir.expenses.cards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.classify.RuleEngine;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.excel.CardXlsParser;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Card statements: the parser on a synthetic workbook laid out like the HDFC export (never a real statement), and the payment matcher
 * on the real schema, with the situations found in the real data: an exact payment, an overpayment, a payment typed as an investment,
 * a payment of an older statement that is not imported, and a payment long after a statement.
 */
class CardStatementTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    CardPaymentMatcher m;
    long savings, card;

    private static void put(Sheet sh, int r, Object... cells) {
        Row row = sh.createRow(r);
        for (int i = 0; i < cells.length; i++) if (cells[i] != null) row.createCell(i).setCellValue(String.valueOf(cells[i]));
    }

    /** Laid out like the real file: values sit in merged-cell columns 0, 4, 9, 12, 18, 20, 23. */
    static Sheet statementSheet() {
        Sheet sh = new HSSFWorkbook().createSheet("Statement");
        put(sh, 0, "Name", null, null, null, "TEST USER");
        put(sh, 2, "Address", null, null, null, "SOME PLACE", null, null, null, null, null, null, null, null, "Credit Card No.: 411111XXXXXX1234");
        put(sh, 5, "Payment Due Date", null, null, null, "11 May, 2026");
        put(sh, 6, "Statement Date", null, null, null, "21 Apr, 2026");
        put(sh, 7, "Total Amount Due", null, null, null, "147.00");
        put(sh, 8, "Minimum Amount Due", null, null, null, "147.00");
        put(sh, 9, "Credit Limit", null, null, null, "5,35,000");
        put(sh, 14, "Opening Bal", null, null, null, "-", "Payment / Credit", null, null, null, "+", "Purchases / Debits", null, null, null, "+", "Finance Charges", null, null, null, "=", "Total Dues");
        put(sh, 15, "50,424.80", null, null, null, null, "50,427.00", null, null, null, null, "148.95", null, null, null, null, "0.00", null, null, null, null, "147.00");
        put(sh, 18, "Transaction type", null, null, null, "Primary / Addon Customer Name", null, null, null, null, "Date & Time", null, null, "Description", null, null, null, null, null, "REWARDS", null, "AMT", null, null, "Debit / Credit");
        put(sh, 19, "Domestic", null, null, null, "TEST USER", null, null, null, null, "29/03/2026 / 23:48", null, null, "CREDIT CARD PAYMENT Net Banking (Ref# 1)", null, null, null, null, null, null, null, "50,425.00", null, null, "Cr");
        put(sh, 20, "Domestic", null, null, null, "TEST USER", null, null, null, null, "19/04/2026 / 09:43", null, null, "UBER INDIA SYSTEMS PRI V GURGAON", null, null, null, null, null, null, null, "2.00");
        put(sh, 21, "Domestic", null, null, null, "TEST USER", null, null, null, null, "19/04/2026 / 09:43", null, null, "UBER INDIA SYSTE PVT L TD NOIDA", null, null, null, null, null, null, null, "146.95");
        put(sh, 22, "Domestic", null, null, null, "TEST USER", null, null, null, null, "19/04/2026 / 00:00", null, null, "UBER INDIA SYSTEMS PRI V GURGAON", null, null, null, null, null, null, null, "2.00", null, null, "Cr");
        put(sh, 24, "Reward Points Summary");
        return sh;
    }

    /** A fully paid card has nothing due, and HDFC prints "Nil" instead of a due date (the real Sep 2025 statement). */
    @Test void nilDueDateMeansNoDueDate() {
        Sheet sh = statementSheet();
        put(sh, 5, "Payment Due Date", null, null, null, "Nil");
        CardXlsParser.Statement st = new CardXlsParser().parse(sh);
        assertThat(st.dueDate).isNull();
        assertThat(st.statementDate).hasToString("2026-04-21");
    }

    @Test void garbledStatementDateStillFails() {
        Sheet sh = statementSheet();
        put(sh, 6, "Statement Date", null, null, null, "Nil");
        assertThatThrownBy(() -> new CardXlsParser().parse(sh)).isInstanceOf(ImportException.class).hasMessageContaining("Unreadable date");
    }

    @Test void parsesHeaderSummaryAndRows() {
        Sheet sh = statementSheet();
        assertThat(CardXlsParser.isCard(sh)).isTrue();
        CardXlsParser.Statement st = new CardXlsParser().parse(sh);
        assertThat(st.cardMasked).isEqualTo("411111XXXXXX1234");
        assertThat(st.last4).isEqualTo("1234");
        assertThat(st.statementDate).hasToString("2026-04-21");
        assertThat(st.dueDate).hasToString("2026-05-11");
        assertThat(st.openingPaise).isEqualTo(5042480);
        assertThat(st.creditsPaise).isEqualTo(5042700);
        assertThat(st.purchasesPaise).isEqualTo(14895);
        assertThat(st.totalDuePaise).isEqualTo(14700);
        assertThat(st.calcDuePaise()).isEqualTo(14675);   // to the paisa; the statement prints 147
        assertThat(st.rows).hasSize(4);
        assertThat(st.rows.get(0).direction).isEqualTo("credit");
        assertThat(st.rows.get(0).amountPaise).isEqualTo(5042500);
        assertThat(st.rows.get(1).direction).isEqualTo("debit");
        assertThat(st.rows.get(1).time).isEqualTo("09:43");
        assertThat(st.rows.get(3).direction).isEqualTo("credit");
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }

    @Test void aBankStatementIsNotACardStatement() {
        Sheet sh = new HSSFWorkbook().createSheet("s");
        put(sh, 0, "Date", "Narration", "Chq./Ref.No.", "Value Dt", "Withdrawal Amt.", "Deposit Amt.", "Closing Balance");
        assertThat(CardXlsParser.isCard(sh)).isFalse();
    }

    @Test void everyWordingOfABillPaymentIsRecognised() {
        for (String d : List.of("CREDIT CARD PAYMENT Net Banking (Ref# 1)", "BILL PAYMENT",
                "Netbanking Funds Trans fer (Ref# 00000000000122016363915)", "ONLINE TRF - PYMT RECD - THANK YOU (Ref# ST1)",
                "BPPY CC PAYMENT BD0161 08BALAAAIYZ3K (Ref# ST2)"))
            assertThat(CardImportService.isBillPayment(d)).as(d).isTrue();
        for (String d : List.of("10% Swiggy CashBack", "UBER INDIA SYSTEMS PRI V GURGAON", "TATA PAYMENTS LIMITED MUMBAI"))
            assertThat(CardImportService.isBillPayment(d)).as(d).isFalse();
    }

    @Test void checksFailWhenRowsDoNotAddUp() {
        CardXlsParser.Statement st = new CardXlsParser().parse(statementSheet());
        st.purchasesPaise = 99999;
        assertThat(CardImportService.checks(st)).anyMatch(c -> !c.ok());
    }

    @Test void aPaisaOfRoundingBetweenTheSummaryAndTheRowsIsAccepted() {
        CardXlsParser.Statement st = new CardXlsParser().parse(statementSheet());
        st.purchasesPaise += 2;
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }

    @Test void adjustmentPairsLeftOutOfTheSummaryDoNotBlockTheImport() {
        CardXlsParser.Statement st = new CardXlsParser().parse(statementSheet());
        st.rows.add(new CardXlsParser.CardRow(st.statementDate, "00:00", "PRINCIPAL DEBIT ADJ", 5000, "debit", ""));
        st.rows.add(new CardXlsParser.CardRow(st.statementDate, "00:00", "PRINCIPAL CREDIT ADJ", 5000, "credit", ""));
        assertThat(CardImportService.checks(st)).allMatch(c -> c.ok());
    }

    // ------------------------------------------------------------------ matcher

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        jdbc = JdbcClient.create(new SingleConnectionDataSource(url, true));
        ObjectMapper om = new ObjectMapper();
        m = new CardPaymentMatcher(jdbc, om, new RuleEngine(jdbc, om));
        savings = id("SELECT id FROM accounts WHERE institution = 'HDFC'");
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name, account_number_last4) VALUES (1, 'HDFC', 'credit_card', 'Card 1234', '1234')").update();
        card = id("SELECT id FROM accounts WHERE kind = 'credit_card'");
    }

    long id(String sql, Object... p) { return jdbc.sql(sql).params(p).query(Long.class).single(); }

    /** A statement as commit stores it, with its net charges as one purchase row. */
    long statement(String date, String due, long opening, long credits, long purchases, long totalDue) {
        jdbc.sql("INSERT INTO statement_imports (account_id, bank, file_name, file_sha256, file_format, parser_version, status) VALUES (?, 'HDFC', 'f', ?, 'xls', 'card-1', 'committed')")
                .params(card, "sha" + date).update();
        long imp = id("SELECT MAX(id) FROM statement_imports");
        jdbc.sql("INSERT INTO card_statements (import_id, account_id, statement_date, due_date, opening_paise, credits_paise, purchases_paise, finance_paise, total_due_paise, calc_due_paise) " +
                 "VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)").params(imp, card, date, due, opening, credits, purchases, totalDue, opening - credits + purchases).update();
        return id("SELECT MAX(id) FROM card_statements");
    }

    long cardRow(long stmt, String date, long paise, String dir, String type, String desc) {
        String key = stmt + date + paise + dir + desc;
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, raw_description, txn_type, dedupe_key, card_statement_id) " +
                 "VALUES (?, 'bank_import', ?, ?, ?, ?, ?, ?, ?)").params(card, date, paise, dir, desc, type, key, stmt).update();
        return id("SELECT MAX(id) FROM transactions");
    }

    long payment(String date, long paise, String narration, String type) {
        String key = date + paise + narration;
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, raw_description, txn_type, dedupe_key) VALUES (?, 'bank_import', ?, ?, 'debit', ?, ?, ?)")
                .params(savings, date, paise, narration, type, key).update();
        return id("SELECT MAX(id) FROM transactions");
    }

    long linked(long txn) { return jdbc.sql("SELECT COALESCE(SUM(amount_paise), 0) FROM card_bill_payments WHERE payment_txn_id = ?").param(txn).query(Long.class).single(); }

    static final String N = "IB BILLPAY DR-HDFC92-411111XXXXXX1234";

    @Test void aPaymentSplitAcrossTwoBillsMarksBothPaid() {
        long s1 = statement("2026-04-21", "2026-05-11", 0, 0, 100000, 100000);
        long s2 = statement("2026-05-21", "2026-06-10", 100000, 150000, 50000, 0);
        cardRow(s2, "2026-05-01", 150000, "credit", "cc_payment", "CREDIT CARD PAYMENT Net Banking");
        payment("2026-05-01", 150000, N, "cc_payment");
        m.run(1);
        String settled = "SELECT COALESCE(SUM(amount_paise), 0) FROM card_bill_payments WHERE COALESCE(settles_statement_id, statement_id) = ?";
        assertThat(id(settled, s1)).isEqualTo(100000);
        assertThat(id(settled, s2)).isEqualTo(50000);
    }

    @Test void exactPaymentLinksAndOlderPaymentStaysUncovered() {
        // statement carries 50,424.80 from an older statement, paid in the cycle by 50,425 (an older, not imported, statement)
        long s = statement("2026-04-21", "2026-05-11", 5042480, 5042700, 14895, 14700);
        cardRow(s, "2026-03-29", 5042500, "credit", "cc_payment", "CREDIT CARD PAYMENT Net Banking");
        cardRow(s, "2026-04-19", 14695, "debit", "expense", "UBER");
        cardRow(s, "2026-04-19", 200, "debit", "expense", "UBER");
        cardRow(s, "2026-04-19", 200, "credit", "refund", "UBER reversal");
        long older = payment("2026-03-29", 5042500, N, "cc_payment");
        long exact = payment("2026-05-01", 14675, N, "cc_payment");
        long late = payment("2026-06-27", 102300, N, "cc_payment");   // pays a later statement that is not imported
        m.run(1);
        assertThat(linked(older)).isZero();               // it paid the opening balance: nothing itemised, still stands in for spend
        assertThat(linked(exact)).isEqualTo(14675);
        assertThat(linked(late)).isZero();
        assertThat(id("SELECT payment_txn_id FROM card_payment_pairs")).isEqualTo(older);   // the card's own payment row was paired
        m.run(1);                                         // idempotent
        assertThat(linked(exact)).isEqualTo(14675);
        assertThat(id("SELECT COUNT(*) FROM card_bill_payments")).isEqualTo(1);
    }

    @Test void overpaymentCoversTheStatementAndLeavesTheSurplusUncovered() {
        long s = statement("2026-04-21", "2026-05-11", 723980, 866430, 533800, 391400);
        cardRow(s, "2026-03-29", 724000, "credit", "cc_payment", "CREDIT CARD PAYMENT Net Banking");
        cardRow(s, "2026-04-10", 142430, "credit", "refund", "10% Swiggy CashBack");
        payment("2026-03-29", 724000, N, "cc_payment");
        long over = payment("2026-05-01", 600190, N, "cc_payment");
        m.run(1);
        // net charges = 5,338.00 - 1,424.30 = 3,913.70; the rest of the 6,001.90 waits for the next statement
        assertThat(linked(over)).isEqualTo(391370);
    }

    @Test void nextStatementPicksUpTheSurplus() {
        long s1 = statement("2026-04-21", "2026-05-11", 0, 0, 100000, 100000);
        long over = payment("2026-05-01", 150000, N, "cc_payment");
        m.run(1);
        assertThat(linked(over)).isEqualTo(100000);
        long s2 = statement("2026-05-21", "2026-06-10", 0, 0, 80000, 80000);
        m.run(1);
        assertThat(linked(over)).isEqualTo(150000);
        assertThat(id("SELECT COALESCE(SUM(amount_paise), 0) FROM card_bill_payments WHERE statement_id = ?", s2)).isEqualTo(50000);
        assertThat(s1).isNotEqualTo(s2);
    }

    @Test void aPaymentWithoutTheCardNumberIsNotLinkedAutomatically() {
        statement("2026-04-21", "2026-05-11", 0, 0, 100000, 100000);
        long cred = payment("2026-05-01", 100000, "UPI-CRED CLUB-CRED.CLUB@AXISB-UTIB0000114-1-PAYMENT ON CRED", "cc_payment");
        m.run(1);
        assertThat(linked(cred)).isZero();
    }

    @Test void aPaymentTypedAsInvestmentNeedsConfirmationThenBecomesACardBill() {
        long s = statement("2026-04-01", "2026-04-21", -16, 0, 5069300, 5069300);
        jdbc.sql("INSERT INTO investments (user_id, kind, institution, name, external_ref_hash, source) VALUES (1,'other','X','Insurance','h','manual')").update();
        long inv = id("SELECT MAX(id) FROM investments");
        long p = payment("2026-04-18", 5069300, "WDL TFR UPI/DR/1/TATA PAY/AIRP/x", "investment");
        jdbc.sql("UPDATE transactions SET investment_id = ? WHERE id = ?").params(inv, p).update();
        m.run(1);
        assertThat(linked(p)).isZero();                                   // never auto-linked
        CardPaymentMatcher.CardLinkView view = m.forTransaction(1, p);
        assertThat(view.candidates()).hasSize(1);          // but suggested
        assertThatThrownBy(() -> m.link(1, p, s, null, false)).isInstanceOf(ImportException.class).hasMessageContaining("CONFIRM_RETYPE");
        m.link(1, p, s, null, true);
        assertThat(linked(p)).isEqualTo(5069300);
        assertThat(jdbc.sql("SELECT txn_type FROM transactions WHERE id = ?").param(p).query(String.class).single()).isEqualTo("cc_payment");
        assertThat(jdbc.sql("SELECT investment_id FROM transactions WHERE id = ?").param(p).query().listOfRows().get(0).get("investment_id")).isNull();   // detached from the holding
        assertThat(id("SELECT COUNT(*) FROM transaction_edits WHERE transaction_id = ? AND field IN ('txnType','investmentId')", p)).isEqualTo(2);
        m.run(1);
        assertThat(linked(p)).isEqualTo(5069300);                         // a hand link survives re-matching
    }

    @Test void unlinkedByHandStaysUnlinked() {
        statement("2026-04-21", "2026-05-11", 0, 0, 100000, 100000);
        long p = payment("2026-05-01", 100000, N, "cc_payment");
        m.run(1);
        assertThat(linked(p)).isEqualTo(100000);
        m.unlink(1, p);
        assertThat(linked(p)).isZero();
        m.run(1);
        assertThat(linked(p)).isZero();
        m.automatic(1, p);
        assertThat(linked(p)).isEqualTo(100000);
    }

    @Test void coveredPaymentIsNotCountedAsSpendOrInvestedAgain() {
        long s = statement("2026-04-21", "2026-05-11", 0, 0, 100000, 100000);
        cardRow(s, "2026-04-10", 100000, "debit", "expense", "SHOP");
        long p = payment("2026-05-01", 100000, N, "cc_payment");
        m.run(1);
        long uncovered = jdbc.sql("SELECT " + CardCoverage.UNCOVERED + " FROM transactions t WHERE t.id = ?")
                .param(p).query(Long.class).single();
        assertThat(uncovered).isZero();
        // an even later edit of the payment's type cannot make it count again
        jdbc.sql("UPDATE transactions SET txn_type = 'investment' WHERE id = ?").param(p).update();
        long invested = jdbc.sql("SELECT COALESCE(SUM(t.amount_paise), 0) FROM transactions t WHERE t.txn_type = 'investment' AND t.direction = 'debit' AND " + CardCoverage.NOT_COVERED_DEBIT)
                .query(Long.class).single();
        assertThat(invested).isZero();
    }

    @Test void anyPaymentCanBeLinkedByHandWithAnAmountAndTwoPaymentsCanSettleOneStatement() {
        long s = statement("2026-04-21", "2026-05-11", 0, 0, 100000, 100000);
        long a = payment("2026-05-02", 60000, "UPI-SOME SHOP-RANDOM NARRATION", "expense");
        long b = payment("2026-05-03", 40000, "NEFT TO FRIEND", "cc_payment");
        m.run(1);
        assertThat(linked(a)).isZero();
        assertThat(linked(b)).isZero();                                   // neither fits the statement's amount, no card number
        List<CardPaymentMatcher.CardPaymentOption> options = m.paymentOptions(1, s, "", false);
        assertThat(options).extracting(o -> o.txnId()).contains(a, b);
        assertThat(m.paymentOptions(1, s, "600", false)).extracting(o -> o.txnId()).containsExactly(a);   // amount search
        assertThat(m.paymentOptions(1, s, "friend", false)).extracting(o -> o.txnId()).containsExactly(b);   // narration search
        m.link(1, a, s, null, true);
        m.link(1, b, s, null, false);
        assertThat(linked(a)).isEqualTo(60000);
        assertThat(linked(b)).isEqualTo(40000);
        m.run(1);
        assertThat(linked(a)).isEqualTo(60000);                           // hand links survive re-matching
        assertThat(m.paymentOptions(1, s, "", true)).isEmpty();           // both are now linked to this statement
    }

    @Test void relinkingTheSamePairReplacesTheAmount() {
        long s = statement("2026-04-21", "2026-05-11", 0, 0, 100000, 100000);
        long p = payment("2026-05-02", 100000, "UPI-ODD", "cc_payment");
        m.link(1, p, s, 30000L, false);
        assertThat(linked(p)).isEqualTo(30000);
        m.link(1, p, s, 100000L, false);                                   // would fail if its own 30000 still counted as used
        assertThat(linked(p)).isEqualTo(100000);
    }

    @Test void aStatementWithNothingDueCanStillBeLinkedByHand() {
        long s = statement("2026-04-21", "2026-05-11", 0, 0, 0, 0);
        long p = payment("2026-04-25", 80000, "UPI-PAID PREVIOUS BILL", "cc_payment");
        m.link(1, p, s, null, false);
        assertThat(linked(p)).isEqualTo(80000);
    }

    @Test void aPaymentEqualToATotalDueLinksToThatStatementNotTheOldestOpenOne() {
        long old = statement("2026-03-21", "2026-04-10", 0, 0, 100000, 100000);     // never paid with a card-numbered payment
        long cur = statement("2026-04-21", "2026-05-11", 0, 0, 50000, 50000);
        long p = payment("2026-05-01", 50000, N, "cc_payment");
        m.run(1);
        assertThat(id("SELECT COUNT(*) FROM card_bill_payments WHERE payment_txn_id = ? AND statement_id = ?", p, cur)).isEqualTo(1);
        assertThat(id("SELECT COUNT(*) FROM card_bill_payments WHERE payment_txn_id = ? AND statement_id = ?", p, old)).isZero();
        assertThat(linked(p)).isEqualTo(50000);
    }

    @Test void aPaymentIsFiledUnderTheStatementCarryingItsCreditRowButSettlesTheBillItPays() {
        long apr = statement("2026-04-21", "2026-05-11", 0, 0, 50000, 50000);
        long may = statement("2026-05-21", "2026-06-10", 0, 50000, 80000, 80000);
        cardRow(may, "2026-05-02", 50000, "credit", "cc_payment", "CREDIT CARD PAYMENT Net Banking");
        long p = payment("2026-05-01", 50000, N, "cc_payment");
        m.run(1);
        assertThat(id("SELECT statement_id FROM card_bill_payments WHERE payment_txn_id = ?", p)).isEqualTo(may);       // where the credit happened
        assertThat(id("SELECT settles_statement_id FROM card_bill_payments WHERE payment_txn_id = ?", p)).isEqualTo(apr);
        CardPaymentMatcher.CardStatementView aprRow = m.cards(1).get(0).statements().stream().filter(x -> x.statementId() == apr).findFirst().orElseThrow();
        assertThat(aprRow.status()).isEqualTo("paid");                                                                   // April's bill is paid
        assertThat(aprRow.payments()).hasSize(1);
    }
}
