package com.mihir.expenses.api;

import com.mihir.expenses.ops.BackupService;
import java.io.File;
import java.util.List;
import org.springframework.lang.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** G-OPS-02: health and data freshness (G-ARCH-01: SQL lives here, not in the controller). */
@Service
public class StatusService {
    public record AccountStatus(long id, String name, String kind, @Nullable String newestTransaction, @Nullable String lastImportAt, long needsReview) {}
    public record StatusView(boolean ok, @Nullable Long schemaVersion, long dbBytes, @Nullable BackupService.BackupInfo lastBackup, boolean ocrAvailable, List<AccountStatus> accounts) {}

    private final JdbcClient jdbc;
    private final BackupService backups;
    private final String dbPath;

    public StatusService(JdbcClient jdbc, BackupService backups, @Value("${tracker.db-path}") String dbPath) {
        this.jdbc = jdbc;
        this.backups = backups;
        this.dbPath = dbPath;
    }

    public StatusView status(long userId) {
        boolean ok = jdbc.sql("PRAGMA quick_check").query(String.class).single().equals("ok");
        Long schema = jdbc.sql("SELECT MAX(CAST(version AS INTEGER)) FROM flyway_schema_history WHERE success = 1").query(Long.class).optional().orElse(null);
        List<BackupService.BackupInfo> list = backups.list();
        List<AccountStatus> accounts = jdbc.sql("""
            SELECT a.id, a.display_name AS name, a.kind,
                   (SELECT MAX(t.txn_date) FROM transactions t WHERE t.account_id = a.id AND t.deleted_at IS NULL) AS newestTransaction,
                   (SELECT MAX(i.committed_at) FROM statement_imports i WHERE i.account_id = a.id AND i.status = 'committed') AS lastImportAt,
                   (SELECT COUNT(*) FROM transactions t WHERE t.account_id = a.id AND t.deleted_at IS NULL AND t.needs_review = 1) AS needsReview
            FROM accounts a WHERE a.user_id = :uid ORDER BY a.display_name""").param("uid", userId).query(AccountStatus.class).list();
        return new StatusView(ok, schema, new File(dbPath).length(), list.isEmpty() ? null : list.get(0), com.mihir.expenses.importers.pdf.IciciCardPdfParser.tesseractAvailable(), accounts);
    }
}
