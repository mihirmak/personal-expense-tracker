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
 * Recompute dedupe keys after DedupeKeys started ignoring leading zeros on numeric refs, so rows already
 * imported from Excel ({@code 0000} + RRN) still match the same rows in a PDF (bare RRN).
 *
 * Only rows whose stored key is exactly the old formula are touched. trg_lock_bank_rows blocks changes to
 * dedupe_key, so it is dropped for the update and re-created from its own stored definition.
 */
public class V8__normalize_dedupe_keys extends BaseJavaMigration {

    private record Row(long id, long accountId, String newKey) {}

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<Row> changes = new ArrayList<>();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                     "SELECT id, account_id, direction, amount_paise, balance_after_paise, bank_ref, txn_date, dedupe_key " +
                     "FROM transactions WHERE dedupe_key IS NOT NULL AND balance_after_paise IS NOT NULL " +
                     "AND trim(bank_ref) GLOB '0[0-9]*'")) {
            while (rs.next()) {
                String ref = rs.getString("bank_ref").trim();
                if (!ref.matches("\\d+")) continue;
                long acct = rs.getLong("account_id"), amt = rs.getLong("amount_paise"), bal = rs.getLong("balance_after_paise");
                String dir = rs.getString("direction");
                String oldKey = DedupeKeys.sha256(acct + "|" + dir + "|" + amt + "|" + bal + "|" + ref);
                if (!oldKey.equals(rs.getString("dedupe_key"))) continue;   // computed some other way: leave it
                String newKey = DedupeKeys.of(acct, dir, amt, bal, ref, rs.getString("txn_date"));
                if (!newKey.equals(oldKey)) changes.add(new Row(rs.getLong("id"), acct, newKey));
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
                    try (ResultSet rs = taken.executeQuery()) { if (rs.next()) continue; }   // would collide: keep the old key
                    upd.setString(1, r.newKey());
                    upd.setLong(2, r.id());
                    upd.executeUpdate();
                }
            }
            if (trigger != null) s.execute(trigger);
        }
    }
}
