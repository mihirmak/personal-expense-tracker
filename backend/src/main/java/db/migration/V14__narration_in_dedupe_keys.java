package db.migration;

import com.mihir.expenses.importers.DedupeKeys;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Re-key bank-import rows of every bank except HDFC so the narration is part of the dedupe key (see
 * DedupeKeys.narrationFor). Only rows whose stored key is exactly the old formula are touched, and a row is left
 * alone when its new key is already taken. trg_lock_bank_rows blocks changes to dedupe_key, so it is dropped for
 * the update and re-created from its own stored definition (same approach as V8).
 */
public class V14__narration_in_dedupe_keys extends BaseJavaMigration {

    private record Row(long id, long accountId, String newKey) {}

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<Row> changes = new ArrayList<>();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                     "SELECT t.id, t.account_id, t.direction, t.amount_paise, t.balance_after_paise, t.bank_ref, t.txn_date, " +
                     "t.raw_description, t.dedupe_key, a.institution FROM transactions t JOIN accounts a ON a.id = t.account_id " +
                     "WHERE t.source = 'bank_import' AND t.dedupe_key IS NOT NULL AND t.balance_after_paise IS NOT NULL")) {
            while (rs.next()) {
                String narration = DedupeKeys.narrationFor(rs.getString("institution"), rs.getString("raw_description"));
                if (narration == null) continue;   // HDFC: narration stays out of the key
                long acct = rs.getLong("account_id"), amt = rs.getLong("amount_paise"), bal = rs.getLong("balance_after_paise");
                String dir = rs.getString("direction"), ref = rs.getString("bank_ref"), date = rs.getString("txn_date");
                String oldKey = DedupeKeys.of(acct, dir, amt, bal, ref, date);
                if (!oldKey.equals(rs.getString("dedupe_key"))) continue;   // computed some other way: leave it
                String newKey = DedupeKeys.of(acct, dir, amt, bal, ref, date, narration);
                changes.add(new Row(rs.getLong("id"), acct, newKey));
            }
        }
        if (changes.isEmpty()) return;

        String trigger = null;
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT sql FROM sqlite_master WHERE type = 'trigger' AND name = 'trg_lock_bank_rows'")) {
            if (rs.next()) trigger = rs.getString(1);
        }
        try (Statement s = c.createStatement()) {
            if (trigger != null) s.execute("DROP TRIGGER trg_lock_bank_rows");
            try (PreparedStatement taken = c.prepareStatement("SELECT 1 FROM transactions WHERE account_id = ? AND dedupe_key = ?");
                 PreparedStatement upd = c.prepareStatement("UPDATE transactions SET dedupe_key = ? WHERE id = ?")) {
                for (Row r : changes) {
                    taken.setLong(1, r.accountId());
                    taken.setString(2, r.newKey());
                    try (ResultSet rs = taken.executeQuery()) { if (rs.next()) continue; }
                    upd.setString(1, r.newKey());
                    upd.setLong(2, r.id());
                    upd.executeUpdate();
                }
            }
            if (trigger != null) s.execute(trigger);
        }
    }
}
