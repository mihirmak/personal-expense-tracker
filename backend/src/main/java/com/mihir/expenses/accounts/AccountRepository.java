package com.mihir.expenses.accounts;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL for accounts and categories. Controllers only translate HTTP to these calls. */
@Repository
public class AccountRepository {
    /** One account as the UI lists it. For a card the balance is minus the total due at the last statement; for cash it is the sum of its entries. */
    public record AccountView(long id, String institution, String kind, String displayName, String last4, Long balancePaise, String lastStatementTo) {}

    /** What the caller may supply to create an account. */
    public record NewAccount(String institution, String displayName, String last4, String kind) {
        /** Same rules and messages the endpoint has always had. */
        public NewAccount checked() {
            String k = kind == null ? "savings" : kind;
            if (!List.of("savings", "credit_card").contains(k)) throw new IllegalArgumentException("kind must be savings or credit_card");
            if (institution == null || institution.isBlank() || displayName == null || displayName.isBlank())
                throw new IllegalArgumentException("institution and displayName are required");
            return new NewAccount(institution.trim().toUpperCase(), displayName.trim(), last4, k);
        }
    }

    public record Category(long id, String name, String kind, boolean mine) {}

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public List<AccountView> list(long userId) {
        return jdbc.sql("""
            SELECT a.id, a.institution, a.kind, a.display_name AS displayName, a.account_number_last4 AS last4,
              CASE WHEN a.kind = 'credit_card'
                THEN (SELECT -cs.total_due_paise FROM card_statements cs WHERE cs.account_id = a.id ORDER BY cs.statement_date DESC LIMIT 1)
              WHEN a.kind = 'cash'
                THEN (SELECT COALESCE(SUM(CASE direction WHEN 'credit' THEN amount_paise ELSE -amount_paise END), 0)
                      FROM transactions WHERE account_id = a.id AND deleted_at IS NULL)
                ELSE (SELECT balance_after_paise FROM transactions WHERE account_id = a.id AND source = 'bank_import'
                      ORDER BY txn_date DESC, id DESC LIMIT 1)
              END AS balancePaise,
              (SELECT MAX(period_to) FROM statement_imports WHERE account_id = a.id AND status = 'committed') AS lastStatementTo
            FROM accounts a WHERE a.user_id = ? ORDER BY a.id""").param(userId).query(AccountView.class).list();
    }

    /** Validates, inserts and returns the new id. */
    public long add(long userId, NewAccount request) {
        NewAccount a = request.checked();
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name, account_number_last4) VALUES (?, ?, ?, ?, ?)")
                .params(userId, a.institution(), a.kind(), a.displayName(), a.last4()).update();
        return jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
    }

    /** The shared categories plus this user's own. */
    public List<Category> categories(long userId) {
        return jdbc.sql("SELECT id, name, kind, user_id IS NOT NULL AS mine FROM categories WHERE user_id IS NULL OR user_id = ? ORDER BY kind, name").param(userId).query(Category.class).list();
    }

    /** True when the id is a shared category or one of this user's own (use before storing a category on a transaction or rule). */
    public boolean canUseCategory(long userId, long categoryId) {
        return jdbc.sql("SELECT COUNT(*) FROM categories WHERE id = ? AND (user_id IS NULL OR user_id = ?)").params(categoryId, userId).query(Long.class).single() > 0;
    }

    public long addCategory(long userId, String name, String kind) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 40) throw new IllegalArgumentException("name is required (up to 40 characters)");
        if (!List.of("expense", "income", "other").contains(kind)) throw new IllegalArgumentException("kind must be expense, income or other");
        if (jdbc.sql("SELECT COUNT(*) FROM categories WHERE lower(name) = lower(?) AND (user_id IS NULL OR user_id = ?)").params(n, userId).query(Long.class).single() > 0)
            throw new com.mihir.expenses.importers.ImportException(409, "A category with this name already exists.");
        jdbc.sql("INSERT INTO categories (name, kind, is_system, user_id) VALUES (?, ?, 0, ?)").params(n, kind, userId).update();
        return jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
    }

    public void renameCategory(long userId, long id, String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 40) throw new IllegalArgumentException("name is required (up to 40 characters)");
        requireOwnCategory(userId, id);
        if (jdbc.sql("SELECT COUNT(*) FROM categories WHERE lower(name) = lower(?) AND id <> ? AND (user_id IS NULL OR user_id = ?)").params(n, id, userId).query(Long.class).single() > 0)
            throw new com.mihir.expenses.importers.ImportException(409, "A category with this name already exists.");
        jdbc.sql("UPDATE categories SET name = ? WHERE id = ?").params(n, id).update();
    }

    /** Only your own, and only when nothing uses it. */
    public void deleteCategory(long userId, long id) {
        requireOwnCategory(userId, id);
        long used = jdbc.sql("SELECT (SELECT COUNT(*) FROM transactions WHERE category_id = :id) + (SELECT COUNT(*) FROM categorization_rules WHERE set_category_id = :id)")
                .param("id", id).query(Long.class).single();
        if (used > 0) throw new com.mihir.expenses.importers.ImportException(409, "This category is used by " + used + " transaction(s) or rule(s); change those first.");
        jdbc.sql("DELETE FROM categories WHERE id = ?").param(id).update();
    }

    private void requireOwnCategory(long userId, long id) {
        if (jdbc.sql("SELECT COUNT(*) FROM categories WHERE id = ? AND user_id = ?").params(id, userId).query(Long.class).single() == 0)
            throw new com.mihir.expenses.importers.ImportException(404, "Category not found (shared categories cannot be changed)");
    }
}
