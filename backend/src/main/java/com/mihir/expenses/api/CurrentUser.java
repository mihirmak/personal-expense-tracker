package com.mihir.expenses.api;

import com.mihir.expenses.importers.ImportException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** The user the UI has selected: sent on every call as the X-User-Id header. Missing header = user 1 (the original user). */
@Component
public class CurrentUser {
    public static final String HEADER = "X-User-Id";
    private final JdbcClient jdbc;
    public CurrentUser(JdbcClient jdbc) { this.jdbc = jdbc; }

    public long id() {
        long id = 1;
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a) {
            HttpServletRequest req = a.getRequest();
            String h = req.getHeader(HEADER);
            if (h != null && !h.isBlank()) {
                try { id = Long.parseLong(h.trim()); }
                catch (NumberFormatException e) { throw new ImportException(400, "Invalid " + HEADER); }
            }
        }
        if (jdbc.sql("SELECT COUNT(*) FROM users WHERE id = ?").param(id).query(Long.class).single() == 0)
            throw new ImportException(400, "Unknown user " + id);
        return id;
    }

    /** The cash account of a user (created with the user). */
    public long cashAccountId() {
        return jdbc.sql("SELECT id FROM accounts WHERE kind = 'cash' AND user_id = ?").param(id()).query(Long.class).single();
    }
}
