package com.mihir.expenses;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mihir.expenses.importers.DedupeKeys;
import java.nio.file.Path;
import java.sql.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** V8 re-keys rows imported with zero-padded refs, and leaves the read-only trigger in place. */
class DedupeKeyMigrationTest {
    @TempDir Path dir;

    @Test void v8RekeysPaddedRefs() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("m.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).target("7").load().migrate();
        try (Connection c = DriverManager.getConnection(url); Statement s = c.createStatement()) {
            String padded = DedupeKeys.sha256("2|debit|1200|26066978|0000670227147014");     // key as the old code stored it
            String zeros = DedupeKeys.sha256("2|credit|156200|47599933|000000000000000");
            String other = DedupeKeys.sha256("2|debit|500|100|CITIN0001");                    // non-numeric ref: unchanged
            s.execute("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, balance_after_paise, bank_ref, dedupe_key) VALUES " +
                    "(2,'bank_import','2026-12-02',1200,'debit',26066978,'0000670227147014','" + padded + "')," +
                    "(2,'bank_import','2025-07-01',156200,'credit',47599933,'000000000000000','" + zeros + "')," +
                    "(2,'bank_import','2026-01-01',500,'debit',100,'CITIN0001','" + other + "')");

            Flyway.configure().dataSource(url, null, null).load().migrate();

            try (ResultSet rs = s.executeQuery("SELECT dedupe_key FROM transactions ORDER BY id")) {
                rs.next(); assertThat(rs.getString(1)).isEqualTo(DedupeKeys.of(2, "debit", 1200, 26066978, "670227147014", "2026-12-02"));
                rs.next(); assertThat(rs.getString(1)).isEqualTo(DedupeKeys.of(2, "credit", 156200, 47599933, null, "2025-07-01"));
                rs.next(); assertThat(rs.getString(1)).isEqualTo(other);
            }
            assertThatThrownBy(() -> s.execute("UPDATE transactions SET amount_paise = 1 WHERE bank_ref = 'CITIN0001'"))
                    .hasMessageContaining("read-only");
        }
    }
}
