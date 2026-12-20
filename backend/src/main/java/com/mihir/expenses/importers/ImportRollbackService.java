package com.mihir.expenses.importers;

import com.mihir.expenses.api.CurrentUser;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Undo a committed statement import: remove the rows it added and everything that hangs off them, as one all-or-nothing
 * step, so the same file can be imported again after the parser or rules are fixed. Without this, a bad import could only
 * be repaired by editing the database by hand (imported rows are protected by triggers).
 *
 * <p>What is removed: the import's transactions (and their edit history, bill links, card-payment links, redemption pairs),
 * a card statement it created, valuations it recorded, and the import row itself. What is kept: the other side of any
 * transfer that was paired with a removed row (it is just unlinked, and pairs up again on re-import), counterparties and
 * categories. An audit line goes to {@code import_rollbacks}. PPF statement imports have their own table and are not covered.
 */
@Service
public class ImportRollbackService {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final CurrentUser user;

    public ImportRollbackService(JdbcClient jdbc, TransactionTemplate tx, CurrentUser user) {
        this.jdbc = jdbc; this.tx = tx; this.user = user;
    }

    /** What a rollback would remove, for the confirmation dialog. */
    public ImportViews.RollbackImpact impact(long importId) {
        Map<String, Object> imp = owned(importId);
        return new ImportViews.RollbackImpact(importId, (String) imp.get("file_name"),
                count("SELECT COUNT(*) FROM transactions WHERE import_id = ?", importId),
                count("SELECT COUNT(*) FROM transactions WHERE import_id = ? AND user_overridden_fields <> '[]'", importId),
                count("SELECT COUNT(*) FROM bill_payments WHERE txn_id IN (SELECT id FROM transactions WHERE import_id = ?)", importId),
                "committed".equals(imp.get("status")));
    }

    public ImportViews.RollbackResult rollback(long importId) {
        return tx.execute(s -> {
            Map<String, Object> imp = owned(importId);
            if (!"committed".equals(imp.get("status")))
                throw new ImportException(409, "Only a committed import can be rolled back.");

            long rows = count("SELECT COUNT(*) FROM transactions WHERE import_id = ?", importId);
            long edited = count("SELECT COUNT(*) FROM transactions WHERE import_id = ? AND user_overridden_fields <> '[]'", importId);
            String mine = "(SELECT id FROM transactions WHERE import_id = ?)";
            String stmt = "(SELECT id FROM card_statements WHERE import_id = ?)";

            // transfer partners that live in other imports: unlink (same end state as "Unlink" in the UI), and leave a trace
            long unlinked = count("SELECT COUNT(*) FROM transactions WHERE import_id IS NOT ? AND transfer_group_id IN " +
                    "(SELECT transfer_group_id FROM transactions WHERE import_id = ? AND transfer_group_id IS NOT NULL)", importId);
            run("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) " +
                     "SELECT id, 'transferLink', 'import #' || ? || ' rolled back', NULL FROM transactions " +
                     "WHERE import_id IS NOT ? AND transfer_group_id IN (SELECT transfer_group_id FROM transactions WHERE import_id = ? AND transfer_group_id IS NOT NULL)", importId);
            run("UPDATE transactions SET transfer_group_id = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') " +
                     "WHERE import_id IS NOT ? AND transfer_group_id IN (SELECT transfer_group_id FROM transactions WHERE import_id = ? AND transfer_group_id IS NOT NULL)", importId);

            // children of the rows (foreign keys point at them)
            run("DELETE FROM transaction_edits WHERE transaction_id IN " + mine, importId);
            run("DELETE FROM bill_payments WHERE txn_id IN " + mine, importId);
            run("DELETE FROM bill_ignored_txns WHERE txn_id IN " + mine, importId);
            run("DELETE FROM card_bill_payments WHERE payment_txn_id IN " + mine + " OR statement_id IN " + stmt + " OR settles_statement_id IN " + stmt, importId);
            run("DELETE FROM card_payment_pairs WHERE card_credit_txn_id IN " + mine + " OR payment_txn_id IN " + mine, importId);
            run("DELETE FROM card_payment_ignored WHERE txn_id IN " + mine, importId);
            run("DELETE FROM redemption_pairs WHERE redemption_txn_id IN " + mine + " OR investment_txn_id IN " + mine, importId);
            run("DELETE FROM redemption_manual WHERE redemption_txn_id IN " + mine, importId);
            run("UPDATE ppf_entries SET matched_txn_id = NULL WHERE matched_txn_id IN " + mine, importId);

            // the rows themselves: the delete trigger stands aside only while the marker row exists, and only in this transaction
            jdbc.sql("INSERT INTO rollback_guard (id) VALUES (1)").update();
            run("DELETE FROM transactions WHERE import_id = ?", importId);
            jdbc.sql("DELETE FROM rollback_guard").update();

            run("DELETE FROM card_statements WHERE import_id = ?", importId);
            run("DELETE FROM investment_valuations WHERE import_id = ?", importId);

            jdbc.sql("INSERT INTO import_rollbacks (user_id, import_id, file_name, bank, period_from, period_to, rows_removed, edited_rows_removed) VALUES (?,?,?,?,?,?,?,?)")
                    .params(user.id(), importId, imp.get("file_name"), imp.get("bank"), imp.get("period_from"), imp.get("period_to"), rows, edited).update();
            run("DELETE FROM statement_imports WHERE id = ?", importId);

            return new ImportViews.RollbackResult(importId, rows, edited, unlinked);
        });
    }

    private Map<String, Object> owned(long importId) {
        return jdbc.sql("SELECT i.id, i.status, i.file_name, i.bank, i.period_from, i.period_to FROM statement_imports i " +
                        "JOIN accounts a ON a.id = i.account_id WHERE i.id = ? AND a.user_id = ?")
                .params(importId, user.id()).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ImportException(404, "Import not found"));
    }

    /** Counts rows. Every '?' in these statements is the same import id, so one id is bound to all of them. */
    private long count(String sql, long importId) {
        return jdbc.sql(sql).params(binds(sql, importId)).query(Long.class).single();
    }

    private void run(String sql, long importId) {
        jdbc.sql(sql).params(binds(sql, importId)).update();
    }

    private static java.util.List<Object> binds(String sql, long importId) {
        int n = (int) sql.chars().filter(c -> c == '?').count();
        return java.util.Collections.nCopies(n, (Object) importId);
    }
}
