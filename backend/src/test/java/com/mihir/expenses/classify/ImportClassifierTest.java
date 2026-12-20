package com.mihir.expenses.classify;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.bills.BillMatcher;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class ImportClassifierTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    BillMatcher matcher;
    ImportClassifier classifier;
    long hdfc;
    int seq;

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        jdbc = JdbcClient.create(new SingleConnectionDataSource(url, true));
        matcher = new BillMatcher(jdbc);
        classifier = new ImportClassifier(jdbc, new RuleEngine(jdbc, new ObjectMapper()), matcher, new CounterpartyService(jdbc));
        hdfc = id("SELECT id FROM accounts WHERE institution = 'HDFC'");
    }

    long id(String sql, Object... p) { return jdbc.sql(sql).params(p).query(Long.class).single(); }
    long category(String name) { return id("SELECT id FROM categories WHERE name = ?", name); }

    long row(String date, long paise, String name, String type, String category, String overridden) {
        String key = "k" + (++seq);
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, raw_description, counterparty_name, " +
                 "txn_type, category_id, user_overridden_fields, dedupe_key) VALUES (?, 'bank_import', ?, ?, 'debit', ?, ?, ?, ?, ?, ?)")
                .params(hdfc, date, paise, name + " UPI", name, type, category(category), overridden, key).update();
        return id("SELECT id FROM transactions WHERE dedupe_key = ?", key);
    }

    ImportClassifier.Suggestion classify(String name, long paise) {
        return classifier.classify(new RuleEngine.Facts("UPI", "debit", name + " UPI", name, paise), "HDFC", null, 1);
    }

    @Test void handEditsOfAPayeeAreReusedUntilTheyDisagree() {
        row("2026-01-05", 5000, "PREET N", "expense", "Entertainment", "[\"categoryId\"]");
        ImportClassifier.Suggestion s = classify("PREET N", 7000);
        assertEquals(category("Entertainment"), s.result().categoryId());
        assertEquals("your earlier edits", s.source());
        row("2026-02-05", 5000, "PREET N", "expense", "Food", "[\"categoryId\"]");
        assertNull(classify("PREET N", 7000).source());
    }

    @Test void aBillsAmountDecidesAndItsInvestmentPaymentsAreLinked() {
        jdbc.sql("INSERT INTO bill_receivers (user_id, name) VALUES (1, 'LIC')").update();
        long receiver = id("SELECT id FROM bill_receivers WHERE name = 'LIC'");
        jdbc.sql("INSERT INTO bill_receiver_hints (receiver_id, kind, value) VALUES (?, 'text', 'BILLDESK')").param(receiver).update();
        jdbc.sql("INSERT INTO bills (user_id, receiver_id, name, frequency, due_day, anchor_month, expected_amount_paise, amount_tolerance_pct) " +
                 "VALUES (1, ?, 'Policy', 'yearly', 30, 4, 1416300, 5)").param(receiver).update();
        long bill = id("SELECT MAX(id) FROM bills");
        long paid = row("2025-04-14", 1416368, "BILLDESK", "investment", "Investment", "[\"txnType\"]");
        jdbc.sql("INSERT INTO bill_payments (bill_id, txn_id, period, amount_paise, method) VALUES (?, ?, '2025-04', 1416368, 'manual')")
                .params(bill, paid).update();

        ImportClassifier.Suggestion s = classify("BILLDESK", 1416368);
        assertEquals("investment", s.result().txnType());
        assertEquals("bill: Policy", s.source());
        assertNotEquals("investment", classify("BILLDESK", 29900).result().txnType());

        long next = row("2026-04-14", 1416368, "BILLDESK", "investment", "Investment", "[]");
        long recharge = row("2026-04-20", 29900, "BILLDESK", "investment", "Investment", "[]");
        matcher.run(1);
        assertEquals(1, id("SELECT COUNT(*) FROM bill_payments WHERE txn_id = ?", next));
        assertEquals(0, id("SELECT COUNT(*) FROM bill_payments WHERE txn_id = ?", recharge));
    }

    @Test void aSessionAnswersLikeOneOffCallsAndReadsHistoryOnce() {
        row("2026-01-05", 5000, "PREET N", "expense", "Entertainment", "[\"categoryId\"]");
        row("2026-01-06", 5000, "ASHA K", "expense", "Food", "[\"categoryId\"]");
        ImportClassifier.Session session = classifier.session(1);
        for (String name : new String[] {"PREET N", "ASHA K", "NOBODY", "PREET N"})
            for (long paise : new long[] {100, 7000}) {
                RuleEngine.Facts f = new RuleEngine.Facts("UPI", "debit", name + " UPI", name, paise);
                assertEquals(classifier.classify(f, "HDFC", null, 1), session.classify(f, "HDFC", null), name + " " + paise);
            }
    }

    @Test void aRowThatPaidAFixedAmountBillSaysNothingAboutOtherAmounts() {
        jdbc.sql("INSERT INTO bill_receivers (user_id, name) VALUES (1, 'Insurer')").update();
        long receiver = id("SELECT id FROM bill_receivers WHERE name = 'Insurer'");
        jdbc.sql("INSERT INTO bills (user_id, receiver_id, name, frequency, due_day, anchor_month, expected_amount_paise, amount_tolerance_pct) " +
                 "VALUES (1, ?, 'Premium', 'yearly', 30, 4, 1000000, 5)").param(receiver).update();   // no hints: only the history path can answer
        long bill = id("SELECT MAX(id) FROM bills");
        long paid = row("2025-04-14", 1000000, "GATEWAY X", "investment", "Investment", "[\"txnType\"]");
        jdbc.sql("INSERT INTO bill_payments (bill_id, txn_id, period, amount_paise, method) VALUES (?, ?, '2025-04', 1000000, 'manual')")
                .params(bill, paid).update();
        assertEquals("your earlier edits", classify("GATEWAY X", 1010000).source());   // within 5 %: same use
        assertNull(classify("GATEWAY X", 29900).source());                                // a recharge through the same gateway: no guess
    }
}
