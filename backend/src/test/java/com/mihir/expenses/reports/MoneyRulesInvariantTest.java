package com.mihir.expenses.reports;

import static org.junit.jupiter.api.Assertions.*;

import com.mihir.expenses.api.CurrentUser;
import com.mihir.expenses.api.PeriodReportController;
import com.mihir.expenses.api.ReportController;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * The counting rules live once, in the v_txn_effect view (V23). These tests pin what the rules say and that every screen
 * that reads them agrees: the Money flow row, the Reports totals, and the drill-down lists behind each number.
 */
class MoneyRulesInvariantTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    ReportController flow;
    PeriodReportController period;
    long hdfc, card, fd, family;
    int seq;

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        jdbc = JdbcClient.create(new SingleConnectionDataSource(url, true));
        CurrentUser user = new CurrentUser(jdbc);
        flow = new ReportController(new com.mihir.expenses.reports.ReportService(jdbc), user);
        period = new PeriodReportController(new com.mihir.expenses.reports.PeriodReportService(jdbc), user);
        hdfc = jdbc.sql("SELECT id FROM accounts WHERE institution = 'HDFC'").query(Long.class).single();
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name) VALUES (1, 'HDFC', 'credit_card', 'Card')").update();
        card = jdbc.sql("SELECT id FROM accounts WHERE kind = 'credit_card'").query(Long.class).single();
        fd = holding("fd", "Bank FD");
        family = holding("family", "Mom");
    }

    long holding(String kind, String name) {
        jdbc.sql("INSERT INTO investments (user_id, kind, institution, name, external_ref_hash, source) VALUES (1, ?, 'X', ?, ?, 'manual')").params(kind, name, "h" + name).update();
        return jdbc.sql("SELECT id FROM investments WHERE name = ?").param(name).query(Long.class).single();
    }

    long txn(long account, String type, String direction, long paise, Long investment) {
        String key = "k" + (++seq);
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, txn_type, investment_id, dedupe_key) VALUES (?, 'manual', '2026-05-10', ?, ?, ?, ?, ?)")
                .params(account, paise, direction, type, investment, key).update();
        return jdbc.sql("SELECT id FROM transactions WHERE dedupe_key = ?").param(key).query(Long.class).single();
    }

    static long num(Object o) { return ((Number) o).longValue(); }

    com.mihir.expenses.reports.ReportService.MoneyFlowMonth mayRow() {
        return flow.moneyFlow().stream().filter(r -> "2026-05".equals(r.month())).findFirst().orElseThrow();
    }

    void ledger() {
        txn(hdfc, "income", "credit", 100_000, null);                  // salary
        txn(hdfc, "expense", "debit", 25_000, null);
        txn(hdfc, "refund", "credit", 5_000, null);                    // reduces spend
        txn(hdfc, "investment", "debit", 50_000, fd);
        txn(hdfc, "investment_redemption", "credit", 60_000, fd);      // unpaired: all principal, no gain
        txn(hdfc, "investment", "debit", 3_000, family);               // family money: its own column
        txn(hdfc, "self_transfer", "debit", 10_000, null);
        txn(hdfc, "self_transfer", "credit", 10_000, null);
        txn(hdfc, "cc_payment", "debit", 20_000, null);
        txn(card, "cc_payment", "credit", 20_000, null);               // the card's side of that payment
        txn(card, "expense", "debit", 7_000, null);                    // spend on the card
    }

    @Test void rulesGiveTheDocumentedColumns() {
        ledger();
        var m = mayRow();
        assertEquals(100_000L, m.incomePaise());
        assertEquals(25_000L - 5_000L + 7_000L, m.spendPaise(), "expenses net of refunds, card spend included");
        assertEquals(7_000L, num(m.cardSpendPaise()));
        assertEquals(50_000L, m.investedPaise(), "family money is not an investment");
        assertEquals(60_000L, num(m.redeemedPaise()));
        assertEquals(0L, num(m.returnsPaise()), "an unpaired redemption has no gain");
        assertEquals(3_000L, num(m.familyPaise()));
        assertEquals(20_000L, num(m.cardBillsPaise()));
        assertEquals(10_000L, num(m.selfOutPaise()));
        assertEquals(10_000L, num(m.selfInPaise()));
        assertEquals(num(m.totalCount()), num(m.countedCount()), "every row of this ledger is accounted for somewhere");
    }

    @Test void reportsTotalsEqualTheMoneyFlowRow() {
        ledger();
        var m = mayRow();
        var totals = period.report("2026-05-01", "2026-05-31").totals();
        String why = " must agree between Money flow and Reports";
        assertEquals(m.incomePaise(), totals.incomePaise(), "income" + why);
        assertEquals(m.spendPaise(), totals.spendPaise(), "spend" + why);
        assertEquals(m.investedPaise(), totals.investedPaise(), "invested" + why);
        assertEquals(m.redeemedPaise(), totals.redeemedPaise(), "redeemed" + why);
        assertEquals(m.returnsPaise(), totals.returnsPaise(), "returns" + why);
        assertEquals(m.familyPaise(), totals.familyPaise(), "family" + why);
        assertEquals(m.cardBillsPaise() - m.cardBillsCoveredPaise(), totals.cardBillsPaise(), "uncovered card bills" + why);
        assertEquals(m.cardBillsCoveredPaise(), totals.cardBillsCoveredPaise(), "covered card bills" + why);
        assertEquals(m.totalCount(), totals.totalCount(), "count" + why);
    }

    @Test void drillDownListsAddUpToTheirColumn() {
        ledger();
        var m = mayRow();
        assertEquals(m.spendPaise(), flow.flowTransactions("2026-05", "spend").stream().mapToLong(r -> r.netPaise()).sum());
        assertEquals(m.investedPaise(), flow.flowTransactions("2026-05", "invested").stream().mapToLong(r -> r.netPaise()).sum());
        assertEquals(m.incomePaise(), -flow.flowTransactions("2026-05", "income").stream().mapToLong(r -> r.netPaise()).sum());
        assertTrue(flow.flowTransactions("2026-05", "uncounted").isEmpty());
    }

    @Test void aCardCoveredPaymentIsNotCountedTwice() {
        long pay = txn(hdfc, "expense", "debit", 12_000, null);      // a debit that a card statement already itemises
        jdbc.sql("INSERT INTO statement_imports (account_id, bank, file_name, file_sha256, file_format, parser_version, status) VALUES (?, 'HDFC', 'c.xls', 'cc1', 'xls', 't', 'committed')").param(card).update();
        long imp = jdbc.sql("SELECT id FROM statement_imports WHERE file_sha256 = 'cc1'").query(Long.class).single();
        jdbc.sql("INSERT INTO card_statements (import_id, account_id, statement_date, opening_paise, credits_paise, purchases_paise, total_due_paise, calc_due_paise) VALUES (?, ?, '2026-05-20', 0, 0, 0, 0, 0)").params(imp, card).update();
        long stmt = jdbc.sql("SELECT id FROM card_statements WHERE import_id = ?").param(imp).query(Long.class).single();
        jdbc.sql("INSERT INTO card_bill_payments (statement_id, payment_txn_id, amount_paise, method) VALUES (?, ?, 12000, 'manual')").params(stmt, pay).update();
        assertEquals(0L, num(mayRow().spendPaise()), "its money is already counted on the card rows");
        assertTrue(flow.flowTransactions("2026-05", "uncounted").stream().anyMatch(r -> r.id() == pay),
                "...and it shows up under 'uncounted' rather than vanishing silently");
    }

    @Test void deletedRowsCountForNothing() {
        long t = txn(hdfc, "expense", "debit", 9_000, null);
        jdbc.sql("UPDATE transactions SET deleted_at = '2026-05-11' WHERE id = ?").param(t).update();
        assertTrue(flow.moneyFlow().stream().noneMatch(r -> "2026-05".equals(r.month())));
    }

    @Test void otherUsersRowsAreNeverIncluded() {
        jdbc.sql("INSERT INTO users (name) VALUES ('Other')").update();
        long other = jdbc.sql("SELECT id FROM users WHERE name = 'Other'").query(Long.class).single();
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name) VALUES (?, 'HDFC', 'savings', 'O')").param(other).update();
        long oa = jdbc.sql("SELECT id FROM accounts WHERE user_id = ?").param(other).query(Long.class).single();
        txn(oa, "expense", "debit", 99_000, null);
        assertTrue(flow.moneyFlow().stream().noneMatch(r -> "2026-05".equals(r.month())), "user 1 sees nothing of user 2's spend");
    }
}
