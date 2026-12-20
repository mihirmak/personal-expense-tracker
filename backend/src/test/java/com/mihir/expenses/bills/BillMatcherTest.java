package com.mihir.expenses.bills;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Automatic bill matching on the real schema. Each {@code imported(...)} + {@code m.run(1)} pair is what a statement
 * import does: insert the new rows, then re-run matching inside the same database transaction.
 */
class BillMatcherTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    BillMatcher m;
    long hdfc, sbi, cash;
    int seq;

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        jdbc = JdbcClient.create(new SingleConnectionDataSource(url, true));
        m = new BillMatcher(jdbc);
        hdfc = id("SELECT id FROM accounts WHERE institution = 'HDFC'");
        sbi = id("SELECT id FROM accounts WHERE institution = 'SBI'");
        cash = id("SELECT id FROM accounts WHERE institution = 'CASH'");
    }

    long id(String sql, Object... p) { return jdbc.sql(sql).params(p).query(Long.class).single(); }

    long receiver(String name, String kind, String value) {
        jdbc.sql("INSERT INTO bill_receivers (user_id, name) VALUES (1, ?)").param(name).update();
        long r = id("SELECT id FROM bill_receivers WHERE name = ?", name);
        jdbc.sql("INSERT INTO bill_receiver_hints (receiver_id, kind, value) VALUES (?, ?, ?)").params(r, kind, value).update();
        return r;
    }

    long bill(long receiver, String name, String freq, Integer dueDay, Integer anchor, Long expected) {
        jdbc.sql("INSERT INTO bills (user_id, receiver_id, name, frequency, due_day, anchor_month, expected_amount_paise) VALUES (1, ?, ?, ?, ?, ?, ?)")
                .params(receiver, name, freq, dueDay, anchor, expected).update();
        return id("SELECT MAX(id) FROM bills");
    }

    /** A bank row as an import stores it. Returns its id (an overlapping statement's copy of the same row inserts nothing). */
    long imported(long acct, String date, long paise, String narration, String type) {
        String key = acct + "|" + date + "|" + paise + "|" + narration;
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, raw_description, counterparty_name, txn_type, dedupe_key) " +
                 "VALUES (?, 'bank_import', ?, ?, 'debit', ?, ?, ?, ?) ON CONFLICT (account_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING")
                .params(acct, date, paise, narration, narration.split(" ")[0], type, key).update();
        return id("SELECT id FROM transactions WHERE account_id = ? AND dedupe_key = ?", acct, key);
    }

    long imported(long acct, String date, long paise, String narration) { return imported(acct, date, paise, narration, "expense"); }

    /** period -> amount linked to the bill, in date order of the paying rows. */
    Map<String, Long> periods(long bill) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.sql("SELECT p.period, p.amount_paise FROM bill_payments p JOIN transactions t ON t.id = p.txn_id " +
                "WHERE p.bill_id = ? ORDER BY t.txn_date, t.id").param(bill).query().listOfRows())
            out.merge(String.valueOf(r.get("period")), ((Number) r.get("amount_paise")).longValue(), Long::sum);
        return out;
    }

    String periodOf(long bill, long txn) {
        return jdbc.sql("SELECT period FROM bill_payments WHERE bill_id = ? AND txn_id = ?").params(bill, txn).query(String.class).optional().orElse(null);
    }

    long links(long txn) { return id("SELECT COUNT(*) FROM bill_payments WHERE txn_id = ?", txn); }

    @Test void newStatementsAreTiedToTheirBillsPeriodByPeriod() {
        long r = receiver("Airtel", "text", "AIRTEL");
        long b = bill(r, "Airtel postpaid", "monthly", 5, null, 59900L);
        // statement A (Sep–Oct), before the bill existed
        imported(hdfc, "2026-09-04", 59900, "AIRTEL PAYMENTS BANK UPI");
        imported(hdfc, "2026-10-03", 59900, "AIRTEL PAYMENTS BANK UPI");
        imported(hdfc, "2026-10-07", 25000, "SWIGGY UPI");
        m.run(1);
        assertEquals(Map.of("2026-09", 59900L, "2026-10", 59900L), periods(b));
        // statement B (Nov–Dec): paid early for December (within 10 days of the 5th), and an overlapping copy of an October row
        imported(hdfc, "2026-10-03", 59900, "AIRTEL PAYMENTS BANK UPI");
        imported(hdfc, "2026-11-05", 59900, "AIRTEL PAYMENTS BANK UPI");
        long dec = imported(hdfc, "2026-11-27", 59900, "AIRTEL PAYMENTS BANK UPI");
        m.run(1);
        assertEquals(List.of("2026-09", "2026-10", "2026-11", "2026-12"), new ArrayList<>(periods(b).keySet()));
        assertFalse(periods(b).containsKey("null"));
        assertEquals("2026-12", periodOf(b, dec));
        m.run(1);   // idempotent
        assertEquals(4, id("SELECT COUNT(*) FROM bill_payments WHERE bill_id = ?", b));
    }

    @Test void statementsImportedOutOfOrderStillLandInTheRightPeriod() {
        long b = bill(receiver("Society", "text", "GREEN PARK SOC"), "Maintenance", "monthly", 10, null, 300000L);
        long dec = imported(sbi, "2026-12-09", 300000, "GREEN PARK SOC MAINT");
        m.run(1);
        assertEquals("2026-12", periodOf(b, dec));
        long nov = imported(sbi, "2026-11-08", 300000, "GREEN PARK SOC MAINT");   // the older statement arrives later
        m.run(1);
        assertEquals("2026-11", periodOf(b, nov));
        assertEquals("2026-12", periodOf(b, dec));
    }

    @Test void aLatePaymentSettlesTheMonthItWasLateFor() {
        long b = bill(receiver("Landlord", "text", "RAMESH K"), "Rent", "monthly", 1, null, 2500000L);
        imported(hdfc, "2026-10-01", 2500000, "RAMESH K NEFT");
        long late = imported(hdfc, "2026-12-02", 2500000, "RAMESH K NEFT");   // November's rent, paid in December
        long dec = imported(hdfc, "2026-12-05", 2500000, "RAMESH K NEFT");
        long early = imported(hdfc, "2026-12-30", 2500000, "RAMESH K NEFT");  // January's, a couple of days early
        m.run(1);
        assertEquals("2026-11", periodOf(b, late));
        assertEquals("2026-12", periodOf(b, dec));
        assertEquals("2027-01", periodOf(b, early));
    }

    @Test void oneMissingPaymentDoesNotShiftTheLaterOnes() {
        long b = bill(receiver("Tata Power", "text", "TATA POWER"), "Home meter", "monthly", 15, null, 120000L);
        imported(hdfc, "2026-06-14", 120000, "TATA POWER");
        imported(hdfc, "2026-07-14", 300000, "TATA POWER");   // far off the amount: waits for a decision, July stays open
        long aug = imported(hdfc, "2026-08-14", 120000, "TATA POWER");
        long sep = imported(hdfc, "2026-09-14", 120000, "TATA POWER");
        m.run(1);
        assertEquals("2026-08", periodOf(b, aug));
        assertEquals("2026-09", periodOf(b, sep));
        assertFalse(periods(b).containsKey("2026-07"));
    }

    @Test void quarterlyBillDueInTheMiddleMonthOfCalendarQuarters() {
        long r = receiver("NoBroker", "text", "NOBROKER");
        jdbc.sql("INSERT INTO bills (user_id, receiver_id, name, frequency, due_day, anchor_month, due_month_offset) VALUES (1, ?, 'Rent', 'quarterly', 13, 1, 1)")
                .param(r).update();
        long b = id("SELECT MAX(id) FROM bills");
        long may = imported(hdfc, "2026-05-13", 2250400, "NOBROKER TECHNOLOGIE");
        long aug = imported(hdfc, "2026-08-13", 2250400, "NOBROKER TECHNOLOGIE");
        long nov = imported(hdfc, "2026-11-12", 2250400, "NOBROKER TECHNOLOGIE");
        m.run(1);
        assertEquals("2026-04", periodOf(b, may));
        assertEquals("2026-07", periodOf(b, aug));
        assertEquals("2026-10", periodOf(b, nov));
    }

    @Test void partPaymentsAddUpInOnePeriod() {
        long b = bill(receiver("School", "text", "DPS FEES"), "School fees", "quarterly", 10, 4, 4500000L);
        imported(hdfc, "2026-04-08", 2000000, "DPS FEES");
        imported(sbi, "2026-04-12", 2500000, "DPS FEES");
        long next = imported(hdfc, "2026-07-09", 4500000, "DPS FEES");
        m.run(1);
        assertEquals(Map.of("2026-04", 4500000L, "2026-07", 4500000L), periods(b));
        assertEquals("2026-07", periodOf(b, next));
    }

    @Test void billsOfOneReceiverAreToldApartByAmountAndAJointPaymentIsSplit() {
        long r = receiver("Tata Power", "text", "TATA POWER");
        long home = bill(r, "Home meter", "monthly", 15, null, 120000L);
        long shop = bill(r, "Shop meter", "monthly", 15, null, 450000L);
        long a = imported(hdfc, "2026-10-14", 118000, "TATA POWER BILLDESK");
        long s = imported(hdfc, "2026-10-14", 455000, "TATA POWER BILLDESK");
        long both = imported(hdfc, "2026-11-14", 570000, "TATA POWER BILLDESK");
        m.run(1);
        assertEquals("2026-10", periodOf(home, a));
        assertEquals("2026-10", periodOf(shop, s));
        assertEquals(Map.of("2026-10", 118000L, "2026-11", 120000L), periods(home));
        assertEquals(Map.of("2026-10", 455000L, "2026-11", 450000L), periods(shop));
        assertEquals(2, links(both));
    }

    @Test void unclearPaymentsWaitForAPersonInsteadOfBeingGuessed() {
        long r = receiver("Tata Power", "text", "TATA POWER");
        bill(r, "Home meter", "monthly", 15, null, null);   // amounts vary: both fit every payment
        bill(r, "Shop meter", "monthly", 15, null, null);
        long t = imported(hdfc, "2026-10-14", 118000, "TATA POWER BILLDESK");
        long fixed = bill(receiver("Netflix", "text", "NETFLIX"), "Netflix", "monthly", 2, null, 64900L);
        long odd = imported(hdfc, "2026-10-02", 300000, "NETFLIX COM");   // far from ₹649
        List<BillMatcher.Review> review = m.run(1);
        assertEquals(0, links(t));
        assertEquals(0, links(odd));
        Map<Long, String> reasons = new HashMap<>();
        review.forEach(x -> reasons.put(x.txnId(), x.reason()));
        assertEquals(BillRules.SEVERAL_BILLS, reasons.get(t));
        assertEquals(BillRules.AMOUNT_DIFFERS, reasons.get(odd));
        assertEquals(List.of(fixed), review.stream().filter(x -> x.txnId() == odd).findFirst().orElseThrow().billIds());
    }

    @Test void aPaymentMatchingTwoReceiversIsLeftForReview() {
        bill(receiver("CRED", "text", "CRED"), "Card via CRED", "monthly", 20, null, null);
        bill(receiver("HDFC card", "text", "CREDIT CARD"), "HDFC card", "monthly", 20, null, null);
        long t = imported(hdfc, "2026-10-18", 1500000, "CRED CLUB CREDIT CARD PAYMENT", "cc_payment");
        List<BillMatcher.Review> review = m.run(1);
        assertEquals(0, links(t));
        assertEquals(BillRules.SEVERAL_RECEIVERS, review.get(0).reason());
    }

    @Test void cardPaymentsCanBeBillsButSelfTransfersAndInvestmentsNever() {
        long card = bill(receiver("Scapia", "text", "SCAPIA"), "Scapia card", "monthly", 20, null, null);
        long cc = imported(hdfc, "2026-10-18", 1500000, "SCAPIA CARD PAYMENT", "cc_payment");
        long self = imported(hdfc, "2026-10-19", 1500000, "SCAPIA SELF", "self_transfer");
        long inv = imported(hdfc, "2026-10-19", 900000, "SCAPIA INV", "investment");
        m.run(1);
        assertEquals("2026-10", periodOf(card, cc));
        assertEquals(0, links(self));
        assertEquals(0, links(inv));
        // reclassified as a self transfer later: the automatic link goes on the next run
        jdbc.sql("UPDATE transactions SET txn_type = 'self_transfer' WHERE id = ?").param(cc).update();
        m.run(1);
        assertEquals(0, links(cc));
    }

    @Test void counterpartyAndUpiIdHintsAndCashEntries() {
        jdbc.sql("INSERT INTO counterparties (display_name, kind) VALUES ('BESCOM', 'merchant')").update();
        long cp = id("SELECT id FROM counterparties WHERE display_name = 'BESCOM'");
        long r = receiver("BESCOM", "counterparty", String.valueOf(cp));
        jdbc.sql("INSERT INTO bill_receiver_hints (receiver_id, kind, value) VALUES (?, 'vpa', 'bescom')").param(r).update();
        jdbc.sql("INSERT INTO bill_receiver_hints (receiver_id, kind, value) VALUES (?, 'text', 'BESCOM')").param(r).update();   // for cash, typed by hand
        long b = bill(r, "Electricity", "monthly", 25, null, null);
        long t1 = imported(hdfc, "2026-10-20", 150000, "UPI 1234");
        jdbc.sql("UPDATE transactions SET counterparty_id = ? WHERE id = ?").params(cp, t1).update();
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, raw_description, counterparty_vpa, txn_type, dedupe_key) " +
                 "VALUES (?, 'bank_import', '2026-11-21', 160000, 'debit', 'UPI 5678', 'bescom.billdesk@hdfcbank', 'expense', 'vpa-row')").param(sbi).update();
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, channel, counterparty_name, txn_type, client_request_id) " +
                 "VALUES (?, 'manual', '2026-12-24', 170000, 'debit', 'CASH', 'BESCOM counter', 'expense', 'c1')").param(cash).update();
        m.run(1);
        assertEquals(Map.of("2026-10", 150000L, "2026-11", 160000L, "2026-12", 170000L), periods(b));
    }

    @Test void handMadeLinksAndUnlinksSurviveLaterImports() {
        long r = receiver("Airtel", "text", "AIRTEL");
        long b = bill(r, "Airtel postpaid", "monthly", 5, null, 59900L);
        long unlinked = imported(hdfc, "2026-10-03", 59900, "AIRTEL PAYMENTS BANK UPI");   // actually a gift recharge
        long manual = imported(hdfc, "2026-10-20", 59900, "MISC UPI");                     // October's bill, paid through another app
        m.run(1);
        assertEquals("2026-10", periodOf(b, unlinked));
        // what the Bills tab does: unlink one, link the other by hand
        jdbc.sql("DELETE FROM bill_payments WHERE txn_id = ?").param(unlinked).update();
        jdbc.sql("INSERT INTO bill_ignored_txns (txn_id) VALUES (?)").param(unlinked).update();
        jdbc.sql("INSERT INTO bill_payments (bill_id, txn_id, period, amount_paise, method) VALUES (?, ?, '2026-10', 59900, 'manual')").params(b, manual).update();
        imported(hdfc, "2026-11-04", 59900, "AIRTEL PAYMENTS BANK UPI");   // next statement
        m.run(1);
        assertEquals(0, links(unlinked));
        assertEquals("2026-10", periodOf(b, manual));
        assertEquals("manual", jdbc.sql("SELECT method FROM bill_payments WHERE txn_id = ?").param(manual).query(String.class).single());
        assertEquals(Map.of("2026-10", 59900L, "2026-11", 59900L), periods(b));
    }

    @Test void irregularBillsJustCollectPayments() {
        long b = bill(receiver("Plumber", "text", "SURESH PLUMB"), "Plumbing", "irregular", null, null, null);
        imported(cash, "2026-03-01", 80000, "SURESH PLUMB");
        imported(cash, "2026-09-11", 120000, "SURESH PLUMB");
        m.run(1);
        assertEquals(Map.of("null", 200000L), periods(b));
    }

    @Test void deletedRowsLoseTheirLinks() {
        long b = bill(receiver("Airtel", "text", "AIRTEL"), "Airtel", "monthly", 5, null, null);
        long t = imported(cash, "2026-10-03", 59900, "AIRTEL");
        jdbc.sql("INSERT INTO bill_payments (bill_id, txn_id, period, amount_paise, method) VALUES (?, ?, '2026-10', 59900, 'manual')").params(b, t).update();
        jdbc.sql("UPDATE transactions SET deleted_at = '2026-12-01' WHERE id = ?").param(t).update();
        m.run(1);
        assertEquals(0, links(t));
    }

    @Test void otherUsersBillsAreUntouched() {
        jdbc.sql("INSERT INTO users (id, name) VALUES (2, 'Asha')").update();
        jdbc.sql("INSERT INTO bill_receivers (user_id, name) VALUES (2, 'Airtel')").update();
        long r2 = id("SELECT id FROM bill_receivers WHERE user_id = 2");
        jdbc.sql("INSERT INTO bill_receiver_hints (receiver_id, kind, value) VALUES (?, 'text', 'AIRTEL')").param(r2).update();
        jdbc.sql("INSERT INTO bills (user_id, receiver_id, name, frequency, due_day) VALUES (2, ?, 'Asha phone', 'monthly', 5)").param(r2).update();
        long t = imported(hdfc, "2026-10-03", 59900, "AIRTEL PAYMENTS BANK UPI");   // user 1's account
        m.run(1);
        m.run(2);
        assertEquals(0, links(t));
    }
}
