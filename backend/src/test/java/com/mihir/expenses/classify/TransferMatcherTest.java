package com.mihir.expenses.classify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Self-transfer pairing on the real schema: legs marked by hand with no common RRN, ambiguity, manual link / unlink. */
class TransferMatcherTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    TransferMatcher m;
    long hdfc, sbi;

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        jdbc = JdbcClient.create(new SingleConnectionDataSource(url, true));
        ObjectMapper om = new ObjectMapper();
        m = new TransferMatcher(jdbc, new RuleEngine(jdbc, om), om);
        hdfc = jdbc.sql("SELECT id FROM accounts WHERE institution = 'HDFC'").query(Long.class).single();
        sbi = jdbc.sql("SELECT id FROM accounts WHERE institution = 'SBI'").query(Long.class).single();
    }

    private long row(long acct, String date, long paise, String dir, String type, String ref) {
        jdbc.sql("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, channel, bank_ref, txn_type, user_overridden_fields, dedupe_key) " +
                 "VALUES (?, 'bank_import', ?, ?, ?, 'NEFT', ?, ?, ?, ?)")
                .params(acct, date, paise, dir, ref, type, type.equals("self_transfer") ? "[\"txnType\"]" : "[]", ref).update();
        return jdbc.sql("SELECT id FROM transactions WHERE dedupe_key = ?").param(ref).query(Long.class).single();
    }

    private String group(long id) {
        return jdbc.sql("SELECT transfer_group_id FROM transactions WHERE id = ?").param(id).query(String.class).optional().orElse(null);
    }

    @Test void bothLegsMarkedByHandArePaired() {
        long out = row(sbi, "2026-11-01", 500000, "debit", "self_transfer", "SBI-1");
        long in = row(hdfc, "2026-11-02", 500000, "credit", "self_transfer", "HDFC-9");
        m.run(1);
        assertThat(group(out)).isNotNull().isEqualTo(group(in));
    }

    @Test void ambiguousPairsAreLeftAlone() {
        long out = row(sbi, "2026-11-01", 100000, "debit", "self_transfer", "a1");
        long in1 = row(hdfc, "2026-11-01", 100000, "credit", "self_transfer", "a2");
        long in2 = row(hdfc, "2026-11-02", 100000, "credit", "self_transfer", "a3");
        m.run(1);
        assertThat(group(out)).isNull();
        assertThat(group(in1)).isNull();
        assertThat(m.candidates(1, out)).extracting(r -> ((Number) r.get("id")).longValue()).containsExactly(in1, in2);
        m.link(1, out, in2);
        assertThat(group(out)).isEqualTo(group(in2));
        assertThat(group(in1)).isNull();
    }

    @Test void unmarkedOrFarApartRowsAreNotAutoPaired() {
        long out = row(sbi, "2026-11-01", 200000, "debit", "self_transfer", "b1");
        long exp = row(hdfc, "2026-11-01", 200000, "credit", "income", "b2");
        long far = row(sbi, "2026-11-01", 300000, "debit", "self_transfer", "b3");
        long farIn = row(hdfc, "2026-11-10", 300000, "credit", "self_transfer", "b4");
        m.run(1);
        assertThat(group(out)).isNull(); assertThat(group(exp)).isNull();
        assertThat(group(far)).isNull(); assertThat(group(farIn)).isNull();
    }

    @Test void manualLinkMakesBothSelfTransfersAndUnlinkSticks() {
        long out = row(sbi, "2026-11-05", 700000, "debit", "self_transfer", "c1");
        long in = row(hdfc, "2026-11-05", 700000, "credit", "income", "c2");
        m.link(1, out, in);
        assertThat(jdbc.sql("SELECT txn_type FROM transactions WHERE id = ?").param(in).query(String.class).single()).isEqualTo("self_transfer");
        assertThat(group(out)).isEqualTo(group(in));
        m.unlink(1, in);
        assertThat(group(out)).isNull(); assertThat(group(in)).isNull();
        m.run(1);   // both are self transfers now and match, but the user unlinked them: stay apart
        assertThat(group(out)).isNull();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM transaction_edits WHERE field = 'transferLink'").query(Long.class).single()).isEqualTo(4);
    }

    @Test void linkRejectsMismatches() {
        long a = row(sbi, "2026-11-05", 100, "debit", "self_transfer", "d1");
        long b = row(hdfc, "2026-11-05", 200, "credit", "self_transfer", "d2");
        long c = row(hdfc, "2026-11-05", 100, "debit", "self_transfer", "d3");
        long d = row(sbi, "2026-11-05", 100, "credit", "self_transfer", "d4");
        assertThatThrownBy(() -> m.link(1, a, b)).hasMessageContaining("amounts differ");
        assertThatThrownBy(() -> m.link(1, a, c)).hasMessageContaining("money out");
        assertThatThrownBy(() -> m.link(1, a, d)).hasMessageContaining("same account");
    }

    /** Same rows, imported in every order with a matcher run after each arrival: the end state must not depend on the order. */
    @Test void endStateDoesNotDependOnArrivalOrder() {
        String[][] spec = {   // account, date, paise, direction, ref
            {"sbi", "2026-11-01", "100000", "debit", "o1"}, {"hdfc", "2026-11-01", "100000", "credit", "o2"}, {"hdfc", "2026-11-02", "100000", "credit", "o3"},
            {"sbi", "2026-11-10", "250000", "debit", "p1"}, {"hdfc", "2026-11-11", "250000", "credit", "p2"}};
        java.util.Set<java.util.Set<String>> expected = null;
        for (int[] perm : permutations(spec.length)) {
            // bank rows cannot be deleted (trigger), so the previous round's rows are soft-deleted and ignored by the matcher
            jdbc.sql("UPDATE transactions SET deleted_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE deleted_at IS NULL").update();
            for (int k : perm) {
                String[] r = spec[k];
                row(r[0].equals("sbi") ? sbi : hdfc, r[1], Long.parseLong(r[2]), r[3], "self_transfer", r[4] + "-" + java.util.Arrays.hashCode(perm));
                m.run(1);
            }
            java.util.Map<String, java.util.Set<String>> byGroup = new java.util.HashMap<>();
            for (var x : jdbc.sql("SELECT transfer_group_id g, bank_ref b FROM transactions WHERE transfer_group_id IS NOT NULL AND deleted_at IS NULL").query().listOfRows())
                byGroup.computeIfAbsent((String) x.get("g"), g -> new java.util.TreeSet<>()).add(((String) x.get("b")).replaceAll("-.*", ""));
            java.util.Set<java.util.Set<String>> pairs = new java.util.HashSet<>(byGroup.values());
            if (expected == null) expected = pairs;
            assertThat(pairs).as("order %s", java.util.Arrays.toString(perm)).isEqualTo(expected);
        }
        // o1 has two candidate credits, so it stays unpaired whatever arrived first; the clear pair always links
        assertThat(expected).containsExactly(java.util.Set.of("p1", "p2"));
    }

    @Test void rerunKeepsGroupsAndHandLinksStable() {
        long out = row(sbi, "2026-11-01", 500000, "debit", "self_transfer", "r1");
        long in = row(hdfc, "2026-11-02", 500000, "credit", "self_transfer", "r2");
        m.run(1);
        String g = group(out);
        m.run(1);
        assertThat(group(out)).isEqualTo(g).isEqualTo(group(in));
        long x = row(sbi, "2026-11-15", 900000, "debit", "self_transfer", "r3");
        long y = row(hdfc, "2026-11-15", 900000, "credit", "income", "r4");
        m.link(1, x, y);
        m.run(1);
        assertThat(group(x)).isNotNull().isEqualTo(group(y));
    }

    /** All orderings of 0..n-1 (n is small). */
    private static java.util.List<int[]> permutations(int n) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        int[] a = java.util.stream.IntStream.range(0, n).toArray();
        permute(a, 0, out);
        return out;
    }
    private static void permute(int[] a, int k, java.util.List<int[]> out) {
        if (k == a.length) { out.add(a.clone()); return; }
        for (int i = k; i < a.length; i++) {
            int t = a[k]; a[k] = a[i]; a[i] = t;
            permute(a, k + 1, out);
            t = a[k]; a[k] = a[i]; a[i] = t;
        }
    }
}
