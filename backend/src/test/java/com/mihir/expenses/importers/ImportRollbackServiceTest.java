package com.mihir.expenses.importers;

import static org.junit.jupiter.api.Assertions.*;

import com.mihir.expenses.api.CurrentUser;
import java.nio.file.Path;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Undoing an import removes exactly that import, leaves everything else, and the file can be imported again. */
class ImportRollbackServiceTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    ImportRollbackService svc;
    long hdfc;
    int seq;

    @BeforeEach void setup() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db") + "?foreign_keys=on";
        Flyway.configure().dataSource(url, null, null).load().migrate();
        SingleConnectionDataSource ds = new SingleConnectionDataSource(url, true);
        jdbc = JdbcClient.create(ds);
        svc = new ImportRollbackService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)), new CurrentUser(jdbc));
        hdfc = jdbc.sql("SELECT id FROM accounts WHERE institution = 'HDFC'").query(Long.class).single();
    }

    long newImport(String sha, String status) {
        jdbc.sql("INSERT INTO statement_imports (account_id, bank, file_name, file_sha256, file_format, parser_version, status) VALUES (?, 'HDFC', ?, ?, 'xls', 'test', ?)")
                .params(hdfc, sha + ".xls", sha, status).update();
        return jdbc.sql("SELECT id FROM statement_imports WHERE file_sha256 = ?").param(sha).query(Long.class).single();
    }

    long row(Long importId, String group, String direction) {
        String key = "k" + (++seq);
        jdbc.sql("INSERT INTO transactions (account_id, source, import_id, txn_date, amount_paise, direction, txn_type, transfer_group_id, dedupe_key) " +
                 "VALUES (?, 'bank_import', ?, '2026-01-05', 1000, ?, 'expense', ?, ?)").params(hdfc, importId, direction, group, key).update();
        return jdbc.sql("SELECT id FROM transactions WHERE dedupe_key = ?").param(key).query(Long.class).single();
    }

    long count(String sql, Object... p) { return jdbc.sql(sql).params(p).query(Long.class).single(); }

    @Test void removesOnlyThatImportAndUnlinksPartners() {
        long a = newImport("aaa", "committed"), b = newImport("bbb", "committed");
        long a1 = row(a, "G1", "debit"); row(a, null, "debit");
        long b1 = row(b, "G1", "credit"); row(b, null, "debit");
        jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, 'category', 'x', 'y')").param(a1).update();

        ImportViews.RollbackImpact impact = svc.impact(a);
        assertEquals(2L, impact.rows());
        assertTrue(impact.canRollback());

        ImportViews.RollbackResult done = svc.rollback(a);
        assertEquals(2L, done.rowsRemoved());
        assertEquals(1L, done.transfersUnlinked());

        assertEquals(0, count("SELECT COUNT(*) FROM transactions WHERE import_id = ?", a));
        assertEquals(2, count("SELECT COUNT(*) FROM transactions WHERE import_id = ?", b));
        assertEquals(0, count("SELECT COUNT(*) FROM statement_imports WHERE id = ?", a));
        assertEquals(1, count("SELECT COUNT(*) FROM statement_imports WHERE id = ?", b));
        assertEquals(0, count("SELECT COUNT(*) FROM transaction_edits WHERE transaction_id = ?", a1));
        assertNull(jdbc.sql("SELECT transfer_group_id FROM transactions WHERE id = ?").param(b1).query(String.class).list().get(0));
        assertEquals(1, count("SELECT COUNT(*) FROM import_rollbacks WHERE import_id = ? AND rows_removed = 2", a));
        assertEquals(0, count("SELECT COUNT(*) FROM rollback_guard"));
    }

    @Test void sameFileCanBeImportedAgainAfterwards() {
        long a = newImport("aaa", "committed");
        row(a, null, "debit");
        svc.rollback(a);
        long again = newImport("aaa", "committed");   // file_sha256 is UNIQUE: only possible because the import row is gone
        row(again, null, "debit");                    // and so are its dedupe keys
        assertEquals(1, count("SELECT COUNT(*) FROM transactions WHERE import_id = ?", again));
    }

    @Test void importedRowsStayProtectedOutsideARollback() {
        long a = newImport("aaa", "committed");
        long t = row(a, null, "debit");
        var ex = assertThrows(Exception.class, () -> jdbc.sql("DELETE FROM transactions WHERE id = ?").param(t).update());
        assertTrue(String.valueOf(ex.getMessage()).contains("cannot be deleted"), ex.getMessage());
    }

    @Test void onlyCommittedImportsOfTheCurrentUserCanBeRolledBack() {
        long pending = newImport("ppp", "previewed");
        assertEquals(409, assertThrows(ImportException.class, () -> svc.rollback(pending)).status());
        assertEquals(404, assertThrows(ImportException.class, () -> svc.rollback(99999)).status());

        jdbc.sql("INSERT INTO users (name) VALUES ('Other')").update();
        long other = jdbc.sql("SELECT id FROM users WHERE name = 'Other'").query(Long.class).single();
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name) VALUES (?, 'HDFC', 'savings', 'Other HDFC')").param(other).update();
        long otherAcct = jdbc.sql("SELECT id FROM accounts WHERE user_id = ? AND institution = 'HDFC'").param(other).query(Long.class).single();
        jdbc.sql("INSERT INTO statement_imports (account_id, bank, file_name, file_sha256, file_format, parser_version, status) VALUES (?, 'HDFC', 'o.xls', 'ooo', 'xls', 't', 'committed')").param(otherAcct).update();
        long theirs = jdbc.sql("SELECT id FROM statement_imports WHERE file_sha256 = 'ooo'").query(Long.class).single();
        assertEquals(404, assertThrows(ImportException.class, () -> svc.rollback(theirs)).status(), "user 1 must not undo user 2's import");
        assertEquals(1, count("SELECT COUNT(*) FROM statement_imports WHERE id = ?", theirs));
    }

    @Test void aFailedRollbackChangesNothing() {
        long a = newImport("aaa", "committed");
        long t = row(a, null, "debit");
        // a link table row that nothing in the rollback knows about would make the DELETE fail on its foreign key;
        // simulate with a table the service does not clean: a second statement that points at the row
        jdbc.sql("CREATE TABLE zz_extra (txn_id INTEGER REFERENCES transactions(id))").update();
        jdbc.sql("INSERT INTO zz_extra VALUES (?)").param(t).update();
        assertThrows(Exception.class, () -> svc.rollback(a));
        assertEquals(1, count("SELECT COUNT(*) FROM transactions WHERE import_id = ?", a), "all-or-nothing");
        assertEquals(1, count("SELECT COUNT(*) FROM statement_imports WHERE id = ?", a));
        assertEquals(0, count("SELECT COUNT(*) FROM rollback_guard"), "marker row must not survive a failed rollback");
    }
}
