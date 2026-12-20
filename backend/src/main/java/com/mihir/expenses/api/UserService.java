package com.mihir.expenses.api;

import com.mihir.expenses.importers.ImportException;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Users and their cash account (G-ARCH-01: SQL lives here, not in the controller). */
@Service
public class UserService {
    public record UserView(long id, String name, String ownNames) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public UserService(JdbcClient jdbc, TransactionTemplate tx) { this.jdbc = jdbc; this.tx = tx; }

    public List<UserView> list() {
        return jdbc.sql("SELECT id, name, own_names AS ownNames FROM users ORDER BY id").query(UserView.class).list();
    }

    /** New user + their cash account. ownNames: comma-separated name prefixes their banks print for them. */
    public UserView add(Map<String, String> b) {
        String name = b.get("name");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        String own = normalise(b.get("ownNames"));
        if (jdbc.sql("SELECT COUNT(*) FROM users WHERE lower(name) = lower(?)").param(name.trim()).query(Long.class).single() > 0)
            throw new ImportException(409, "A user with this name already exists.");
        return tx.execute(s -> {
            jdbc.sql("INSERT INTO users (name, own_names) VALUES (?, ?)").params(name.trim(), own).update();
            long id = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
            jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name) VALUES (?, 'CASH', 'cash', 'Cash')").param(id).update();
            return new UserView(id, name.trim(), own);
        });
    }

    public UserView update(long id, Map<String, String> b) {
        if (b.containsKey("ownNames"))
            jdbc.sql("UPDATE users SET own_names = ? WHERE id = ?").params(normalise(b.get("ownNames")), id).update();   // null clears it, like add
        return jdbc.sql("SELECT id, name, own_names AS ownNames FROM users WHERE id = ?").param(id).query(UserView.class).optional()
                .orElseThrow(() -> new ImportException(404, "User not found"));
    }

    private static String normalise(String own) { return own == null ? "" : own.trim().toUpperCase(); }
}
