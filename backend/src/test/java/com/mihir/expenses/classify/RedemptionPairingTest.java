package com.mihir.expenses.classify;

import static org.junit.jupiter.api.Assertions.*;

import com.mihir.expenses.api.*;
import com.mihir.expenses.importers.ImportException;
import java.nio.file.Path;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Pairing redemptions with investment entries, and what each report then counts. */
class RedemptionPairingTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    InvestmentController investments;
    RedemptionController redemptions;
    ReportController flow;
    PeriodReportController period;
    int seq;

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        SingleConnectionDataSource ds = new SingleConnectionDataSource(url, true);
        jdbc = JdbcClient.create(ds);
        CurrentUser user = new CurrentUser(jdbc);
        investments = new InvestmentController(new com.mihir.expenses.investments.InvestmentService(jdbc, java.time.Clock.systemDefaultZone()), user);
        redemptions = new RedemptionController(new com.mihir.expenses.investments.RedemptionService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds))), user);
        flow = new ReportController(new com.mihir.expenses.reports.ReportService(jdbc), user);
        period = new PeriodReportController(new com.mihir.expenses.reports.PeriodReportService(jdbc), user);
    }

    long holding(String kind, long openingPaise) {
        String h = "h" + (++seq);
        jdbc.sql("INSERT INTO investments (user_id, kind, institution, name, external_ref_hash, opening_invested_paise, source) VALUES (1, ?, 'HDFC', ?, ?, ?, 'manual')")
                .params(kind, h, h, openingPaise).update();
        return jdbc.sql("SELECT id FROM investments WHERE external_ref_hash = ?").param(h).query(Long.class).single();
    }

    long row(long holding, String date, long paise, String type) {
        String key = "k" + (++seq);
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, txn_type, investment_id, dedupe_key) VALUES (2, 'bank_import', ?, ?, ?, ?, ?, ?)")
                .params(date, paise, type.equals("investment") ? "debit" : "credit", type, holding, key).update();
        return jdbc.sql("SELECT id FROM transactions WHERE dedupe_key = ?").param(key).query(Long.class).single();
    }

    static long n(Object o) { return ((Number) o).longValue(); }
    void auto() { RedemptionPairing.autoPair(jdbc, 1); }
    com.mihir.expenses.investments.InvestmentService.Holding h(long id) { return investments.get(id, null, null).holding(); }
    long cellTotal(long id, String kind) { return investments.cell(id, kind, null, null).stream().mapToLong(r -> r.netPaise()).sum(); }
    static com.mihir.expenses.investments.RedemptionService.PairRequest pairs(Object... entryAndPrincipal) {
        List<com.mihir.expenses.investments.RedemptionService.PairItem> l = new ArrayList<>();
        for (int i = 0; i < entryAndPrincipal.length; i += 2)
            l.add(new com.mihir.expenses.investments.RedemptionService.PairItem((Long) entryAndPrincipal[i], entryAndPrincipal[i + 1]));
        return new com.mihir.expenses.investments.RedemptionService.PairRequest(l);
    }

    @Test void incomeGetsTheReturnsButNotThePrincipal() {
        long fd = holding("fd", 0);
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, txn_type, dedupe_key) " +
                 "VALUES (2, 'bank_import', '2026-04-01', 20000000, 'credit', 'income', 'salary')").update();
        row(fd, "2026-04-02", 10_000_000, "investment");
        row(fd, "2026-04-20", 12_500_000, "investment_redemption");
        auto();
        var totals = period.report("2026-04-01", "2026-04-30").totals();
        assertEquals(22_500_000, n(totals.incomePaise()));
        assertEquals(22_500_000, n(flow.moneyFlow().get(0).incomePaise()));
        assertEquals(22_500_000, period.transactions("2026-04-01", "2026-04-30", "income", null, null).stream()
                .mapToLong(x -> n(x.amountPaise())).sum());
    }

    @Test void singleEntryPairsItselfAndOnlyTheInterestIsReturns() {
        long fd = holding("fd", 0);
        row(fd, "2025-04-10", 10_000_000, "investment");
        long r = row(fd, "2026-04-10", 10_700_000, "investment_redemption");
        auto(); auto();   // idempotent
        var x = h(fd);
        assertEquals(0, n(x.investedPaise()));
        assertEquals(10_000_000, n(x.redeemedPaise()));
        assertEquals(700_000, n(x.returnsPaise()));
        assertEquals(1, n(x.fullyRedeemed()));
        assertEquals(0, n(x.unpairedCount()));
        assertEquals(0, cellTotal(fd, "invested"));
        assertEquals(10_000_000, cellTotal(fd, "redeemed"));
        assertEquals(700_000, cellTotal(fd, "returns"));

        var month = flow.moneyFlow().stream().filter(m -> "2026-04".equals(m.month())).findFirst().orElseThrow();
        assertEquals(10_000_000, n(month.redeemedPaise()));
        assertEquals(700_000, n(month.returnsPaise()));
        assertEquals(700_000, n(month.incomePaise()));   // only the gain, not the principal
        assertEquals(700_000, n(flow.flowTransactions("2026-04", "income").get(0).amountPaise()));
        assertEquals(n(month.totalCount()), n(month.countedCount()));
        assertEquals(700_000, n(flow.flowTransactions("2026-04", "returns").get(0).amountPaise()));
        assertEquals(-10_000_000, n(flow.flowTransactions("2026-04", "redeemed").get(0).netPaise()));

        var totals = period.report("2026-04-01", "2027-03-31").totals();
        assertEquals(10_000_000, n(totals.redeemedPaise()));
        assertEquals(700_000, n(totals.returnsPaise()));
        assertEquals(700_000, n(totals.incomePaise()));

        // the year it was opened in still shows what was put in
        var past = investments.get(fd, "2025-04-01", "2026-03-31").holding();
        assertEquals(10_000_000, n(past.investedPaise()));
        assertEquals(0, n(past.redeemedPaise()));
        assertEquals(0, n(past.fullyRedeemed()));
        assertEquals(r, redemptions.list(fd).get(0).id());
    }

    @Test void severalEntriesWaitForTheUserThenOnlyThePairedOneIsRedeemed() {
        long mf = holding("mutual_fund", 0);
        long a = row(mf, "2025-01-01", 5_000_000, "investment");
        row(mf, "2025-02-01", 3_000_000, "investment");
        long r = row(mf, "2026-01-01", 5_400_000, "investment_redemption");
        auto();
        assertEquals(1, n(h(mf).unpairedCount()));
        assertEquals(8_000_000, n(h(mf).investedPaise()));
        assertEquals(0, n(h(mf).returnsPaise()));   // nothing is interest until paired
        assertEquals(5_400_000, n(h(mf).redeemedPaise()));

        redemptions.pair(r, pairs(a, "50000"));
        assertEquals(3_000_000, n(h(mf).investedPaise()));
        assertEquals(400_000, n(h(mf).returnsPaise()));
        assertEquals(5_000_000, n(h(mf).redeemedPaise()));
        assertEquals(0, n(h(mf).fullyRedeemed()));
        assertEquals(3_000_000, cellTotal(mf, "invested"));
    }

    @Test void partialLossOpeningBalanceAndUnpair() {
        long x = holding("other", 2_000_000);
        long r1 = row(x, "2025-05-01", 500_000, "investment_redemption");
        auto();   // only the opening balance is open: part of it comes back
        assertEquals(1_500_000, n(h(x).investedPaise()));
        assertEquals(0, n(h(x).returnsPaise()));
        long r2 = row(x, "2025-06-01", 1_200_000, "investment_redemption");
        redemptions.pair(r2, pairs(null, "15000"));   // the rest, at a loss
        assertEquals(0, n(h(x).investedPaise()));
        assertEquals(-300_000, n(h(x).returnsPaise()));
        assertEquals(1, n(h(x).fullyRedeemed()));

        redemptions.pair(r1, pairs());   // unpaired by hand stays unpaired
        auto();
        assertEquals(1, n(h(x).unpairedCount()));
        redemptions.automatic(r1);
        assertEquals(0, n(h(x).unpairedCount()));
    }

    @Test void rejectsBadPairsAndDropsOnesThatStopHolding() {
        long fd = holding("fd", 0), other = holding("fd", 0);
        long a = row(fd, "2025-04-10", 1_000_000, "investment");
        long foreign = row(other, "2025-04-10", 1_000_000, "investment");
        long later = row(fd, "2027-01-01", 1_000_000, "investment");
        long r = row(fd, "2026-04-10", 1_100_000, "investment_redemption");
        assertThrows(ImportException.class, () -> redemptions.pair(r, pairs(foreign, "100")));
        assertThrows(ImportException.class, () -> redemptions.pair(r, pairs(later, "10000", a, "2000")));   // more than received
        assertThrows(ImportException.class, () -> redemptions.pair(r, pairs(a, "10000.01")));
        assertThrows(ImportException.class, () -> redemptions.pair(r, pairs(a, "100", a, "100")));
        redemptions.pair(r, pairs(a, "10000"));
        assertEquals(100_000, n(h(fd).returnsPaise()));

        jdbc.sql("UPDATE transactions SET txn_type = 'expense' WHERE id = ?").param(a).update();
        assertEquals(0, n(h(fd).returnsPaise()));   // ignored at once
        auto();
        assertEquals(0, n(jdbc.sql("SELECT COUNT(*) FROM redemption_pairs").query().singleValue()));
    }

    @Test void moneyReceivedFirstRepaysLaterEntriesWithoutReturns() {
        long x = holding("other", 0);
        long r = row(x, "2021-11-23", 45_000_000, "investment_redemption");
        long a = row(x, "2022-03-01", 10_000_000, "investment");
        long b = row(x, "2022-06-01", 35_000_000, "investment");
        auto();
        assertEquals(1, n(h(x).unpairedCount()));   // never automatic
        assertEquals(2, redemptions.get(r).entries().size());

        redemptions.pair(r, pairs(a, "100000"));
        assertEquals(35_000_000, n(h(x).investedPaise()));
        assertEquals(45_000_000, n(h(x).redeemedPaise()));
        assertEquals(0, n(h(x).returnsPaise()));
        assertEquals(0L, redemptions.list(x).get(0).returnsPaise());

        redemptions.pair(r, pairs(a, "100000", b, "350000"));
        auto();
        assertEquals(0, n(h(x).investedPaise()));
        assertEquals(0, n(h(x).returnsPaise()));
        assertEquals(1, n(h(x).fullyRedeemed()));
        assertEquals(0, n(investments.get(x, "2021-04-01", "2022-01-31").holding().fullyRedeemed()));
    }

    @Test void ppfAndFamilyAreLeftAlone() {
        for (String kind : List.of("ppf", "family")) {
            long x = holding(kind, 0);
            row(x, "2025-01-01", 100_000, "investment");
            row(x, "2025-02-01", 120_000, "investment_redemption");
            auto();
            assertEquals(100_000, n(h(x).investedPaise()));
            assertEquals(120_000, n(h(x).redeemedPaise()));
            assertEquals(0, n(h(x).returnsPaise()));
        }
    }
}
