package com.mihir.expenses.ops;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** G-PROD-06: everything one user owns as a single JSON document, so the data is portable without reading SQLite. */
@Service
public class ExportService {
    private final JdbcClient jdbc;
    private final Clock clock;

    public ExportService(JdbcClient jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    public Map<String, Object> export(long userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exportedAt", Instant.now(clock).toString());
        out.put("format", 1);
        out.put("note", "Money is integer paise. Rows are the raw tables for this user.");
        out.put("accounts", rows("SELECT * FROM accounts WHERE user_id = ? ORDER BY id", userId));
        out.put("transactions", rows("""
            SELECT t.* FROM transactions t JOIN accounts a ON a.id = t.account_id
            WHERE a.user_id = ? AND t.deleted_at IS NULL ORDER BY t.txn_date, t.id""", userId));
        out.put("investments", rows("SELECT * FROM investments WHERE user_id = ? ORDER BY id", userId));
        out.put("valuations", rows("""
            SELECT v.* FROM investment_valuations v JOIN investments i ON i.id = v.investment_id
            WHERE i.user_id = ? ORDER BY v.investment_id, v.as_of_date""", userId));
        out.put("bills", rows("SELECT * FROM bills WHERE user_id = ? ORDER BY id", userId));
        out.put("rules", rows("SELECT * FROM categorization_rules WHERE user_id = ? ORDER BY id", userId));
        out.put("categories", rows("SELECT * FROM categories WHERE user_id IS NULL OR user_id = ? ORDER BY id", userId));
        return out;
    }

    private List<Map<String, Object>> rows(String sql, long userId) {
        return jdbc.sql(sql).param(userId).query().listOfRows();
    }
}
