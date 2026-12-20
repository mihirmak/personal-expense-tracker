package com.mihir.expenses;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Runs the real Flyway migrations against a temporary SQLite file. */
class SchemaTest {
    @TempDir static Path dir;
    static Connection c;

    @BeforeAll static void setup() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        c = DriverManager.getConnection(url);
    }

    @AfterAll static void close() throws Exception { c.close(); }

    private void exec(String sql) throws SQLException { try (Statement s = c.createStatement()) { s.execute(sql); } }

    @Test void seededAccountsAndCategories() throws Exception {
        try (ResultSet rs = c.createStatement().executeQuery("SELECT COUNT(*) FROM accounts WHERE institution IN ('HDFC','SBI','CASH')")) {
            rs.next();
            assertThat(rs.getInt(1)).isEqualTo(3);
        }
    }

    @Test void importedAmountIsReadOnlyButDescriptionIsEditable() throws Exception {
        exec("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, dedupe_key) VALUES (2,'bank_import','2026-11-01',100,'debit','lock-test')");
        exec("UPDATE transactions SET description='Diwali sweets', txn_type='expense' WHERE dedupe_key='lock-test'");
        assertThatThrownBy(() -> exec("UPDATE transactions SET amount_paise=1 WHERE dedupe_key='lock-test'"))
                .hasMessageContaining("read-only");
        assertThatThrownBy(() -> exec("DELETE FROM transactions WHERE dedupe_key='lock-test'"))
                .hasMessageContaining("cannot be deleted");
    }

    @Test void importedRowCanBeFlaggedForReview() throws Exception {
        exec("INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, dedupe_key) VALUES (2,'bank_import','2026-11-03',100,'debit','flag-test')");
        exec("UPDATE transactions SET flagged_at='2026-12-08T00:00:00.000Z', review_note='ask about this' WHERE dedupe_key='flag-test'");
        exec("UPDATE transactions SET flagged_at=NULL, review_note=NULL WHERE dedupe_key='flag-test'");
    }

    @Test void ppfLedgerRowsAreReadOnlyButCanBeMatched() throws Exception {
        exec("INSERT INTO investments (user_id, kind, institution, name, external_ref_hash, source) VALUES (1,'ppf','SBI','PPF test','h-ppf','statement_summary')");
        exec("INSERT INTO ppf_entries (investment_id, entry_date, kind, direction, amount_paise, balance_after_paise, raw_description, dedupe_key) " +
             "VALUES ((SELECT id FROM investments WHERE external_ref_hash='h-ppf'),'2025-04-05','deposit','credit',100,100,'DEP TFR','ppf-k')");
        exec("UPDATE ppf_entries SET match_locked = 1 WHERE dedupe_key='ppf-k'");
        assertThatThrownBy(() -> exec("UPDATE ppf_entries SET amount_paise = 1 WHERE dedupe_key='ppf-k'"))
                .hasMessageContaining("read-only");
    }

    @Test void duplicateDedupeKeyInsertsNothing() throws Exception {
        String ins = "INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, dedupe_key) VALUES (3,'bank_import','2026-11-01',100,'debit','dup-test') " +
                     "ON CONFLICT (account_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING";
        try (Statement s = c.createStatement()) {
            assertThat(s.executeUpdate(ins)).isEqualTo(1);
            assertThat(s.executeUpdate(ins)).isEqualTo(0);
        }
    }

    @Test void doubleSubmittedCashFormCreatesOneRow() throws Exception {
        String ins = "INSERT OR IGNORE INTO transactions (account_id, source, txn_date, amount_paise, direction, client_request_id) VALUES (1,'manual','2026-11-02',500,'debit','req-1')";
        try (Statement s = c.createStatement()) {
            assertThat(s.executeUpdate(ins)).isEqualTo(1);
            assertThat(s.executeUpdate(ins)).isEqualTo(0);
        }
    }
}
