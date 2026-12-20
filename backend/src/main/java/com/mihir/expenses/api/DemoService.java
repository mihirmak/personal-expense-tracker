package com.mihir.expenses.api;

import com.mihir.expenses.importers.ImportException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** G-PROD-10: a separate "Demo" user with six months of invented cash entries, so every page can be tried without importing anything. */
@Service
public class DemoService {
    public static final String NAME = "Demo (sample data)";
    private final JdbcClient jdbc;
    private final UserService users;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DemoService(JdbcClient jdbc, UserService users, TransactionTemplate tx, Clock clock) {
        this.jdbc = jdbc; this.users = users; this.tx = tx; this.clock = clock;
    }

    /** Creates the demo user once; a second call is a 409. Returns the user. */
    public UserService.UserView create() {
        if (jdbc.sql("SELECT COUNT(*) FROM users WHERE name = ?").param(NAME).query(Long.class).single() > 0)
            throw new ImportException(409, "The demo user already exists.");
        UserService.UserView u = users.add(Map.of("name", NAME));
        long cash = jdbc.sql("SELECT id FROM accounts WHERE user_id = ? AND kind = 'cash'").param(u.id()).query(Long.class).single();
        LocalDate first = LocalDate.now(clock).withDayOfMonth(1).minusMonths(5);
        tx.executeWithoutResult(s -> {
            for (int m = 0; m < 6; m++) {
                LocalDate month = first.plusMonths(m);
                add(cash, month.withDayOfMonth(1), 85_000_00, "credit", "income", "Employer", "Salary", "Salary");
                add(cash, month.withDayOfMonth(2), 22_000_00, "debit", "expense", "Landlord", "Rent", "Rent");
                add(cash, month.withDayOfMonth(5), 1_200_00 + m * 50_00, "debit", "expense", "Electricity board", "Bills", "Electricity");
                add(cash, month.withDayOfMonth(9), 3_400_00 + (m % 3) * 400_00, "debit", "expense", "Grocer", "Food", "Groceries");
                add(cash, month.withDayOfMonth(14), 1_800_00, "debit", "expense", "Cafe", "Food", "Eating out");
                add(cash, month.withDayOfMonth(20), 900_00 + (m % 2) * 300_00, "debit", "expense", "Metro", "Transport", "Commute");
                add(cash, month.withDayOfMonth(25), 10_000_00, "debit", "self_transfer", "Own savings", "Self transfer", "Move to savings");
            }
        });
        return u;
    }

    private void add(long account, LocalDate date, long paise, String dir, String type, String payee, String category, String note) {
        jdbc.sql("""
            INSERT INTO transactions (account_id, source, txn_date, amount_paise, direction, channel, counterparty_name, txn_type, category_id, description)
            VALUES (?, 'manual', ?, ?, ?, 'CASH', ?, ?, (SELECT id FROM categories WHERE name = ? AND user_id IS NULL), ?)""")
                .params(account, date.toString(), paise, dir, payee, type, category, note).update();
    }
}
