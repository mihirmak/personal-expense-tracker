package com.mihir.expenses.e2e;

import static org.junit.jupiter.api.Assertions.*;

import com.mihir.expenses.api.TransactionController;
import com.mihir.expenses.importers.DedupeKeys;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.ImportRollbackService;
import com.mihir.expenses.importers.ImportService;
import com.mihir.expenses.importers.ImportViews;
import com.mihir.expenses.importers.StatementValidator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The whole import path against a real (temporary) database and the real Spring wiring: upload -> preview -> commit ->
 * duplicates -> rollback -> re-import, and that one user can never see or change another user's data.
 * The workbook is synthetic, laid out like an HDFC .xls export; no real statement is ever used.
 * Each test gets its own application context and database file.
 */
@SpringBootTest(properties = {"tracker.backup.enabled=false", "tracker.retain-statements=true", "tracker.statements-dir=build/test-statements"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ImportEndToEndTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("tracker.db-path", () -> {
            try { return Files.createTempDirectory("tracker-e2e").resolve("t.db").toString(); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
    }

    @Autowired ImportService imports;
    @Autowired ImportRollbackService rollbacks;
    @Autowired TransactionController transactions;
    @Autowired JdbcClient jdbc;
    @Autowired com.mihir.expenses.importers.StatementStore store;

    @AfterEach void clearRequest() { RequestContextHolder.resetRequestAttributes(); }

    /** Every call after this one is made as that user, exactly as the X-User-Id header does for a real request. */
    void as(long userId) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-User-Id", String.valueOf(userId));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    long count(String sql, Object... p) { return jdbc.sql(sql).params(p).query(Long.class).single(); }
    static long num(Object o) { return ((Number) o).longValue(); }

    static void put(Sheet sh, int r, Object... cells) {
        Row row = sh.createRow(r);
        for (int i = 0; i < cells.length; i++) {
            if (cells[i] == null) continue;
            if (cells[i] instanceof Double d) row.createCell(i).setCellValue(d); else row.createCell(i).setCellValue(String.valueOf(cells[i]));
        }
    }

    /** Two rows: a 29.10 UPI debit and a 100.00 ACH credit, 1,000.00 -> 1,070.90, summary block included so the checks pass. */
    static byte[] hdfcStatement() {
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("Sheet 1");
            put(sh, 0, "Account No :00000000012348491   PRIME POTENTIAL");
            put(sh, 1, "Statement From  :  01/11/2026         To  :  30/11/2026");
            put(sh, 3, "********");
            put(sh, 4, "Date", "Narration", "Chq./Ref.No.", "Value Dt", "Withdrawal Amt.", "Deposit Amt.", "Closing Balance");
            put(sh, 5, "********");
            put(sh, 6, "01/11/26", "UPI-ABC STORE-abcstore@okaxis-UTIB0000553-123456789012-UPI", "0000123456789012", "01/11/26", 29.1, null, 970.9);
            put(sh, 7, "02/11/26", "ACH C- PREMIER ENERGIES LTD-INT-DIV", "ACH0001", "02/11/26", null, 100.0, 1070.9);
            put(sh, 8, "********");
            put(sh, 10, "STATEMENT SUMMARY  :-");
            put(sh, 11, "Opening Balance", "Dr Count", "Cr Count", "Debits", "Credits", "Closing Bal");
            put(sh, 12, 1000.0, 1.0, 1.0, 29.1, 100.0, 1070.9);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    long hdfcAccount(long userId) {
        return jdbc.sql("SELECT id FROM accounts WHERE user_id = ? AND institution = 'HDFC'").param(userId).query(Long.class).single();
    }

    long newUserWithHdfc(String name) {
        jdbc.sql("INSERT INTO users (name) VALUES (?)").param(name).update();
        long id = jdbc.sql("SELECT id FROM users WHERE name = ?").param(name).query(Long.class).single();
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name) VALUES (?, 'HDFC', 'savings', ?)").params(id, name + " HDFC").update();
        return id;
    }

    // -------------------------------------------------------------------------------------------------- golden path

    @Test void uploadCommitAndReimport() {
        as(1);
        long acct = hdfcAccount(1);
        ImportViews.BankImportPreview preview = bank(imports.upload(1, "hdfc.xls", hdfcStatement(), null, acct));
        assertEquals("previewed", preview.status());
        assertEquals(2, preview.rows().size());
        long importId = preview.id();

        ImportViews.BankImportPreview done = bank(imports.commit(1, importId));
        assertEquals("committed", done.status());
        assertEquals(2, (int) done.rowsInserted());

        List<Map<String, Object>> rows = jdbc.sql("SELECT txn_date, amount_paise, direction, balance_after_paise, bank_ref, dedupe_key " +
                "FROM transactions WHERE import_id = ? ORDER BY txn_date").param(importId).query().listOfRows();
        assertEquals(2, rows.size());
        assertEquals("2026-11-01", rows.get(0).get("txn_date"));
        assertEquals(2910L, num(rows.get(0).get("amount_paise")));
        assertEquals("debit", rows.get(0).get("direction"));
        assertEquals(97090L, num(rows.get(0).get("balance_after_paise")));
        assertEquals(10000L, num(rows.get(1).get("amount_paise")));
        assertEquals("credit", rows.get(1).get("direction"));
        assertEquals(107090L, num(rows.get(1).get("balance_after_paise")));

        // the stored key is the documented formula, so the same line from a later export is recognised as a duplicate
        assertEquals(DedupeKeys.of(acct, "debit", 2910, 97090L, (String) rows.get(0).get("bank_ref"), "2026-11-01"), rows.get(0).get("dedupe_key"));

        // the same file again: nothing new, and the result says so
        ImportViews.BankImportPreview again = bank(imports.upload(1, "hdfc.xls", hdfcStatement(), null, acct));
        assertEquals(Boolean.TRUE, again.alreadyImported());
        assertEquals(2, count("SELECT COUNT(*) FROM transactions WHERE account_id = ?", acct));

        // committing twice must not insert twice
        assertEquals(409, assertThrows(ImportException.class, () -> imports.commit(1, importId)).status());
        assertEquals(2, count("SELECT COUNT(*) FROM transactions WHERE account_id = ?", acct));
    }

    @Test void rollbackThenImportAgain() {
        as(1);
        long acct = hdfcAccount(1);
        long first = bank(imports.upload(1, "hdfc.xls", hdfcStatement(), null, acct)).id();
        imports.commit(1, first);

        ImportViews.RollbackImpact impact = rollbacks.impact(first);
        assertEquals(2L, impact.rows());
        ImportViews.RollbackResult undone = rollbacks.rollback(first);
        assertEquals(2L, undone.rowsRemoved());
        assertEquals(0, count("SELECT COUNT(*) FROM transactions WHERE account_id = ?", acct));
        assertEquals(0, count("SELECT COUNT(*) FROM statement_imports"));

        ImportViews.BankImportPreview second = bank(imports.upload(1, "hdfc.xls", hdfcStatement(), null, acct));
        assertNull(second.alreadyImported(), "after a rollback the file is a fresh upload, not a duplicate");
        assertEquals(2, (int) bank(imports.commit(1, second.id())).rowsInserted());
        assertEquals(2, count("SELECT COUNT(*) FROM transactions WHERE account_id = ?", acct));
    }

    // -------------------------------------------------------------------------------------------------- isolation

    @Test void oneUserCannotSeeOrChangeAnothersData() {
        as(1);
        long acct1 = hdfcAccount(1);
        long importId = bank(imports.upload(1, "hdfc.xls", hdfcStatement(), null, acct1)).id();
        imports.commit(1, importId);
        long txnId = jdbc.sql("SELECT id FROM transactions WHERE account_id = ? LIMIT 1").param(acct1).query(Long.class).single();
        assertEquals(2L, transactions.list(Map.of()).total());

        long user2 = newUserWithHdfc("Second");
        as(user2);
        assertEquals(0L, transactions.list(Map.of()).total(), "user 2 sees none of user 1's transactions");
        assertTrue(imports.list(user2).isEmpty(), "nor their import history");
        assertEquals(404, assertThrows(ImportException.class, () -> imports.detail(user2, importId)).status());
        assertEquals(404, assertThrows(ImportException.class, () -> transactions.get(txnId)).status());
        assertEquals(404, assertThrows(ImportException.class, () -> imports.commit(user2, importId)).status());
        assertEquals(404, assertThrows(ImportException.class, () -> rollbacks.rollback(importId)).status());
        assertEquals(404, assertThrows(ImportException.class, () -> rollbacks.impact(importId)).status());
        // the same file is refused rather than quietly merged into the other user's data
        assertEquals(409, assertThrows(ImportException.class, () -> imports.upload(user2, "hdfc.xls", hdfcStatement(), null, hdfcAccount(user2))).status());

        as(1);
        assertEquals(2L, transactions.list(Map.of()).total(), "user 1's data is unchanged");
        assertEquals("committed", imports.detail(1, importId).status());
    }

    private static ImportViews.BankImportPreview bank(ImportViews.ImportPreview p) { return (ImportViews.BankImportPreview) p; }

    /** G-TEST-05: a generated 120-row statement goes through the whole path and re-importing it changes nothing. */
    @Test void aGeneratedStatementImportsOnceAndRollsBackCleanly() {
        as(1);
        long acct = hdfcAccount(1);
        byte[] file = SyntheticStatements.hdfcXls(120, 7);
        ImportViews.BankImportPreview preview = bank(imports.upload(1, "gen.xls", file, null, acct));
        assertEquals(120, preview.rows().size());
        assertTrue(preview.checks().stream().allMatch(StatementValidator.Check::ok), "generated statement must pass every validator check");
        assertEquals(120, (int) bank(imports.commit(1, preview.id())).rowsInserted());
        assertEquals(120, count("SELECT COUNT(*) FROM transactions WHERE import_id = ?", preview.id()));
        assertNotNull(bank(imports.upload(1, "gen.xls", file, null, acct)).alreadyImported(), "same file again is recognised");
        assertEquals(120, count("SELECT COUNT(*) FROM transactions WHERE account_id = ?", acct), "re-upload added nothing");
        rollbacks.rollback(preview.id());
        assertEquals(0, count("SELECT COUNT(*) FROM transactions WHERE account_id = ?", acct));
    }

    /** G-DATA-05: the retained original can be compared with what is stored; unchanged parser means no difference. */
    @Test void reparseOfACommittedImportShowsNoDifferenceAndNeverWrites() {
        as(1);
        long acct = hdfcAccount(1);
        long id = bank(imports.upload(1, "r.xls", SyntheticStatements.hdfcXls(30, 3), null, acct)).id();
        assertThrows(ImportException.class, () -> imports.reparse(1, id, null, store), "a preview cannot be compared");
        imports.commit(1, id);
        long before = count("SELECT COUNT(*) FROM transactions");
        ImportService.ReparseDiff diff = imports.reparse(1, id, null, store);
        assertTrue(diff.identical());
        assertEquals(30, diff.unchanged());
        assertEquals(before, count("SELECT COUNT(*) FROM transactions"));
        assertThrows(ImportException.class, () -> imports.reparse(2, id, null, store), "another user's import is not found");
    }

    @Test void unknownUserIsRejected() {
        as(9999);
        assertEquals(400, assertThrows(ImportException.class, () -> transactions.list(Map.of())).status());
    }
}
