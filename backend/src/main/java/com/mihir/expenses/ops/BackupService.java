package com.mihir.expenses.ops;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Consistent, verified copies of the live database ({@code VACUUM INTO}), kept next to it under {@code backups/}.
 * <ul>
 *   <li><b>pre-migrate</b>: taken automatically before any pending schema migration runs (see {@link MigrationBackupConfig});</li>
 *   <li><b>daily</b>: taken by a background check at most once every 24 hours (works for laptops that sleep at night);</li>
 *   <li><b>manual</b>: the Backup button. Never pruned.</li>
 * </ul>
 * Every backup is opened again and passes {@code PRAGMA integrity_check} before it counts. To restore one, see
 * {@code scripts/restore-backup.sh}.
 */
@Service
public class BackupService {
    private static final Logger log = LoggerFactory.getLogger(BackupService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    public static final String MANUAL = "manual", DAILY = "daily", PRE_MIGRATE = "pre-migrate";

    public record BackupInfo(String name, String kind, long bytes, String modifiedAt) {}

    private final DataSource ds;
    private final Clock clock;
    private final Path dir;
    private final boolean enabled;
    private final int keepDaily, keepPreMigrate;
    /** When set (TRACKER_BACKUP_PASSPHRASE), backups are stored encrypted as {@code .db.enc} and the plain copy is removed. */
    private final char[] passphrase;

    public BackupService(DataSource ds, Clock clock,
                         @Value("${tracker.db-path}") String dbPath,
                         @Value("${tracker.backup.dir:}") String backupDir,
                         @Value("${tracker.backup.enabled:true}") boolean enabled,
                         @Value("${tracker.backup.keep-daily:14}") int keepDaily,
                         @Value("${tracker.backup.keep-pre-migrate:10}") int keepPreMigrate,
                         @Value("${tracker.backup.passphrase:}") String passphrase) {
        this.passphrase = passphrase == null || passphrase.isBlank() ? null : passphrase.toCharArray();
        this.ds = ds;
        this.clock = clock;
        this.dir = backupDir == null || backupDir.isBlank()
                ? Path.of(dbPath).toAbsolutePath().getParent().resolve("backups") : Path.of(backupDir);
        this.enabled = enabled;
        this.keepDaily = keepDaily;
        this.keepPreMigrate = keepPreMigrate;
    }

    public Path directory() { return dir; }

    /** Writes {@code expenses-<yyyyMMdd-HHmmss>-<kind>.db}, verifies it, prunes old ones of the same kind. */
    public synchronized Path backup(String kind) {
        try {
            Files.createDirectories(dir);
            // names sort by time; two backups in the same second get the next free second so the order (and pruning) stays right
            LocalDateTime when = LocalDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
            // a name is also "taken" when a backup of this kind is already named later: after pruning an old name can be free
            // again, and reusing it would make the new file the oldest of its kind and prune it at once
            String name = "expenses-" + STAMP.format(when) + "-" + kind + ".db";
            while (nameTaken(kind, name)) {
                when = when.plusSeconds(1);
                name = "expenses-" + STAMP.format(when) + "-" + kind + ".db";
            }
            Path target = dir.resolve(name);
            try (Connection c = ds.getConnection(); PreparedStatement s = c.prepareStatement("VACUUM INTO ?")) {
                s.setString(1, target.toString());
                s.execute();
            }
            try {
                verify(target);
            } catch (SQLException bad) {
                Files.deleteIfExists(target);   // a backup that cannot be trusted is worse than none
                throw bad;
            }
            if (passphrase != null) {
                Path enc = dir.resolve(name + ".enc");
                try { BackupCrypto.encrypt(target, enc, passphrase); } finally { Files.deleteIfExists(target); }
                target = enc;
            }
            prune(kind);
            log.info("Database backup written: {} ({} bytes{})", target, Files.size(target), passphrase != null ? ", encrypted" : "");
            return target;
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Backup failed: " + e.getMessage(), e);
        }
    }

    /** Opens the file on its own connection and runs {@code PRAGMA integrity_check}; throws unless it says "ok". */
    public static void verify(Path file) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA integrity_check")) {
            String result = rs.next() ? rs.getString(1) : "no result";
            if (!"ok".equals(result)) throw new SQLException("integrity_check failed: " + result);
        }
    }

    private boolean nameTaken(String kind, String name) {
        return Files.exists(dir.resolve(name)) || list().stream().anyMatch(b -> b.kind().equals(kind) && b.name().compareTo(name) >= 0);
    }

    public List<BackupInfo> list() {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            List<BackupInfo> out = new ArrayList<>();
            for (Path p : files.filter(f -> f.getFileName().toString().matches("expenses-.*\\.db(\\.enc)?")).toList()) {
                String name = p.getFileName().toString();
                out.add(new BackupInfo(name, kindOf(name), Files.size(p), Files.getLastModifiedTime(p).toInstant().toString()));
            }
            out.sort(Comparator.comparing(BackupInfo::name).reversed());
            return out;
        } catch (IOException e) {
            throw new IllegalStateException("Could not list backups: " + e.getMessage(), e);
        }
    }

    static String kindOf(String fileName) {
        if (fileName.contains("-" + DAILY)) return DAILY;
        if (fileName.contains("-" + PRE_MIGRATE)) return PRE_MIGRATE;
        return MANUAL;   // includes backups made before kinds existed (expenses-<stamp>.db)
    }

    private void prune(String kind) throws IOException {
        int keep = switch (kind) { case DAILY -> keepDaily; case PRE_MIGRATE -> keepPreMigrate; default -> Integer.MAX_VALUE; };
        if (keep == Integer.MAX_VALUE) return;
        List<BackupInfo> mine = list().stream().filter(b -> b.kind().equals(kind)).toList();   // newest first
        for (int i = keep; i < mine.size(); i++) Files.deleteIfExists(dir.resolve(mine.get(i).name()));
    }

    /**
     * Runs shortly after start-up and then hourly; makes a daily backup when the newest one is over 24 hours old.
     * Hourly (not a 2 a.m. cron) so a laptop that sleeps at night still gets its backup.
     */
    @Scheduled(initialDelayString = "${tracker.backup.initial-delay-ms:60000}", fixedDelayString = "${tracker.backup.check-interval-ms:3600000}")
    void ensureDailyBackup() {
        if (!enabled) return;
        try {
            Instant newest = list().stream().filter(b -> !b.kind().equals(PRE_MIGRATE)).map(b -> Instant.parse(b.modifiedAt()))
                    .max(Comparator.naturalOrder()).orElse(Instant.EPOCH);
            if (newest.isBefore(clock.instant().minusSeconds(24 * 3600L))) backup(DAILY);
        } catch (RuntimeException e) {
            log.error("Scheduled backup failed", e);
        }
    }
}
