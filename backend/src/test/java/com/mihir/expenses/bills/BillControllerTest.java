package com.mihir.expenses.bills;

import static org.junit.jupiter.api.Assertions.*;

import com.mihir.expenses.api.BillController;
import com.mihir.expenses.api.CurrentUser;
import com.mihir.expenses.bills.BillViews.*;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** The Bills API as the Bills tab uses it: create, link / split / unlink by hand, back to automatic, overview, discovery. */
class BillControllerTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    BillController api;
    long hdfc;
    int seq;
    final LocalDate today = LocalDate.now();

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        SingleConnectionDataSource ds = new SingleConnectionDataSource(url, true);
        jdbc = JdbcClient.create(ds);
        api = new BillController(new com.mihir.expenses.bills.BillService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)), new BillMatcher(jdbc), java.time.Clock.systemDefaultZone()), new CurrentUser(jdbc));
        hdfc = jdbc.sql("SELECT id FROM accounts WHERE institution = 'HDFC'").query(Long.class).single();
    }

    long row(LocalDate date, long paise, String narration) {
        String key = "k" + (++seq);
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, raw_description, counterparty_name, txn_type, dedupe_key) " +
                 "VALUES (?, 'bank_import', ?, ?, 'debit', ?, ?, 'expense', ?)").params(hdfc, date.toString(), paise, narration, narration, key).update();
        return jdbc.sql("SELECT id FROM transactions WHERE dedupe_key = ?").param(key).query(Long.class).single();
    }

    BillDetail newBill(String receiver, String hint, Map<String, Object> extra) {
        Map<String, Object> b = new HashMap<>(Map.of("receiverName", receiver, "name", receiver + " bill", "frequency", "monthly", "dueDay", 5,
                "hints", List.of(Map.of("kind", "text", "value", hint))));
        b.putAll(extra);
        return api.create(b);
    }

    @Test void createLinksExistingPaymentsAndShowsState() {
        YearMonth m = YearMonth.from(today);
        long t = row(m.minusMonths(1).atDay(4), 59900, "AIRTEL UPI");
        BillDetail bill = newBill("Airtel", "AIRTEL", Map.of("expectedAmount", "599"));
        assertEquals(59900L, bill.bill().expectedPaise());
        assertEquals(1, bill.payments().size());
        assertEquals(t, bill.payments().get(0).txnId());
        assertEquals("auto", bill.payments().get(0).method());

        BillsOverview all = api.list();
        BillListItem b = all.bills().get(0);
        assertEquals("Airtel", b.bill().receiverName());
        assertNotNull(b.nextDue());
        assertEquals(1, all.receivers().size());
        assertEquals(0, all.reviewCount());
    }

    @Test void splitByHandAcrossTwoBillsOfOneReceiver() {
        long t = row(today.minusDays(3), 300000, "TATA POWER");
        BillDetail home = newBill("Tata Power", "TATA POWER", Map.of("name", "Home meter"));
        long receiver = home.bill().receiverId();
        BillDetail shop = api.create(Map.of("receiverId", receiver, "name", "Shop meter", "frequency", "monthly", "dueDay", 5));
        long homeId = home.bill().id(), shopId = shop.bill().id();
        // two variable-amount bills: the matcher cannot tell, so it asks
        assertEquals(BillRules.SEVERAL_BILLS, api.review().get(0).reason());
        api.link(homeId, t, Map.of("amount", "1200"));
        BillDetail s = api.link(shopId, t, Map.of());              // default: what is left of the payment
        assertEquals(180000L, s.payments().get(0).amountPaise());
        assertTrue(api.review().isEmpty());
        ImportExceptionCheck.expect(422, () -> api.link(homeId, t, Map.of("amount", "2000")));   // 2000 + 1800 > 3000
    }

    @Test void unlinkStaysUnlinkedUntilAutomaticIsChosen() {
        long t = row(today.minusDays(2), 59900, "AIRTEL UPI");
        long id = newBill("Airtel", "AIRTEL", Map.of()).bill().id();
        BillDetail after = api.unlink(id, t);
        assertTrue(after.payments().isEmpty());
        assertEquals(1, after.candidates().size());           // still offered, marked ignored
        assertTrue(after.candidates().get(0).txn().ignored());
        api.matchNow();
        assertTrue(api.get(id).payments().isEmpty());
        api.automatic(t);
        assertEquals(1, api.get(id).payments().size());
    }

    @Test void linkByHandPicksAPeriodAndRejectsOneOffSchedule() {
        long t = row(today.minusDays(1), 4500000, "LIC PREMIUM");
        BillDetail b = newBill("LIC", "XYZ-NOT-IN-NARRATION", Map.of("frequency", "quarterly", "anchorMonth", today.getMonthValue()));
        long id = b.bill().id();
        assertTrue(b.payments().isEmpty());
        String good = YearMonth.from(today).toString();
        String bad = YearMonth.from(today).plusMonths(1).toString();
        ImportExceptionCheck.expectArg(() -> api.link(id, t, Map.of("period", bad)));
        BillDetail linked = api.link(id, t, Map.of("period", good));
        assertEquals(good, linked.payments().get(0).period());
        assertEquals("manual", linked.payments().get(0).method());
    }

    @Test void changingTheScheduleMovesHandMadeLinksIntoValidPeriods() {
        long t = row(today.minusDays(1), 100000, "GYM");
        long id = newBill("Gym", "GYM", Map.of()).bill().id();
        api.link(id, t, Map.of());
        BillDetail q = api.update(id, Map.of("frequency", "yearly", "anchorMonth", 1, "dueDay", 1));
        String p = q.payments().get(0).period();
        assertTrue(p.endsWith("-01"), p);
        BillDetail irr = api.update(id, Map.of("frequency", "irregular"));
        assertNull(irr.payments().get(0).period());
    }

    @Test void movingAQuarterlyBillToCalendarQuartersMovesItsPayments() {
        long t = row(LocalDate.of(2026, 8, 13), 2250400, "NOBROKER TECHNOLOGIE");
        // quarters counted from December (Sep–Nov ...), due on the 1st: 13 Aug is within 30 days of 1 Sep, so it lands in Sep–Nov
        BillDetail b = newBill("NoBroker", "NOBROKER", Map.of("frequency", "quarterly", "dueDay", 1, "anchorMonth", 12));
        long id = b.bill().id();
        assertEquals(3, (int) b.bill().anchorMonth());   // stored as the first quarter of the year that it covers
        assertEquals("2026-09", b.payments().get(0).period());
        api.link(id, t, Map.of());                    // also as a hand-made link, which a schedule change must move too
        BillDetail q = api.update(id, Map.of("anchorMonth", 1, "dueMonthOffset", 1, "dueDay", 13));
        assertEquals("2026-07", q.payments().get(0).period());
        assertEquals(1, (int) q.bill().dueMonthOffset());
        ImportExceptionCheck.expectArg(() -> api.update(id, Map.of("dueMonthOffset", 3)));
    }

    @Test void discoverSuggestsRecurringPayeesNotYetBills() {
        for (int i = 1; i <= 4; i++) row(today.minusMonths(i).withDayOfMonth(7), 49900, "NETFLIX");
        row(today.minusDays(5), 12000, "ONE OFF SHOP");
        List<BillDiscovery> d = api.discover();
        assertEquals(1, d.size());
        assertEquals("NETFLIX", d.get(0).name());
        assertEquals("monthly", d.get(0).frequency());
        assertEquals(7, d.get(0).dueDay());
        assertEquals(49900L, d.get(0).typicalPaise());
        newBill("Netflix", "NETFLIX", Map.of());
        assertTrue(api.discover().isEmpty());
    }

    @Test void receiversNeedUniqueNamesAndCannotBeDeletedWithBills() {
        BillDetail b = newBill("Airtel", "AIRTEL", Map.of());
        long receiverId = b.bill().receiverId();
        ImportExceptionCheck.expect(409, () -> api.createReceiverApi(Map.of("name", "airtel")));
        ImportExceptionCheck.expect(409, () -> api.deleteReceiver(receiverId));
        ImportExceptionCheck.expectArg(() -> api.addHint(receiverId, Map.of("kind", "text", "value", "AI")));
        api.delete(b.bill().id());
        api.deleteReceiver(receiverId);
        assertTrue(api.list().receivers().isEmpty());
    }

    /** Small helper so these tests need nothing beyond JUnit. */
    static final class ImportExceptionCheck {
        static void expect(int status, Runnable r) {
            com.mihir.expenses.importers.ImportException e = assertThrows(com.mihir.expenses.importers.ImportException.class, r::run);
            assertEquals(status, e.status());
        }
        static void expectArg(Runnable r) { assertThrows(IllegalArgumentException.class, r::run); }
    }
}
