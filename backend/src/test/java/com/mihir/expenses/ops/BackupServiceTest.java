package com.mihir.expenses.ops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Backups are consistent copies that are checked before they count, named so they sort by time, and pruned per kind. */
class BackupServiceTest {
    @TempDir Path dir;
    SingleConnectionDataSource ds;
    Path db;

    @BeforeEach void setup() throws Exception {
        db = dir.resolve("expenses.db");
        ds = new SingleConnectionDataSource("jdbc:sqlite:" + db, true);
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE t (v TEXT)");
            s.execute("INSERT INTO t VALUES ('hello')");
        }
    }

    BackupService service(Clock clock, boolean enabled, int keepDaily, int keepPre) {
        return new BackupService(ds, clock, db.toString(), "", enabled, keepDaily, keepPre, "");
    }

    static Clock at(String iso) { return Clock.fixed(Instant.parse(iso), ZoneOffset.UTC); }

    @Test void backupIsAWorkingCopyNextToTheDatabase() throws Exception {
        Path b = service(at("2026-12-19T10:15:30Z"), true, 14, 10).backup(BackupService.MANUAL);
        assertEquals(dir.resolve("backups"), b.getParent());
        assertEquals("expenses-20261219-101530-manual.db", b.getFileName().toString());
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + b); ResultSet rs = c.createStatement().executeQuery("SELECT v FROM t")) {
            assertTrue(rs.next());
            assertEquals("hello", rs.getString(1));
        }
    }

    @Test void aCorruptFileFailsVerification() throws Exception {
        Path junk = dir.resolve("junk.db");
        Files.writeString(junk, "this is not a sqlite database at all, just text padding".repeat(40));
        assertThrows(SQLException.class, () -> BackupService.verify(junk));
    }

    @Test void sameSecondBackupsKeepTheirOrderAndNothingIsOverwritten() {
        BackupService svc = service(at("2026-12-19T10:15:30Z"), true, 14, 10);
        svc.backup(BackupService.MANUAL);
        svc.backup(BackupService.MANUAL);
        List<BackupService.BackupInfo> all = svc.list();
        assertEquals(2, all.size());
        assertEquals("expenses-20261219-101531-manual.db", all.get(0).name(), "newest first");
    }

    @Test void dailyAndPreMigrateAreKeptPerKindButManualNeverPruned() {
        BackupService svc = service(at("2026-12-19T10:00:00Z"), true, 2, 1);
        for (int i = 0; i < 4; i++) svc.backup(BackupService.DAILY);
        for (int i = 0; i < 3; i++) svc.backup(BackupService.PRE_MIGRATE);
        for (int i = 0; i < 3; i++) svc.backup(BackupService.MANUAL);
        List<BackupService.BackupInfo> all = svc.list();
        assertEquals(2, all.stream().filter(b -> b.kind().equals(BackupService.DAILY)).count());
        assertEquals(1, all.stream().filter(b -> b.kind().equals(BackupService.PRE_MIGRATE)).count());
        assertEquals(3, all.stream().filter(b -> b.kind().equals(BackupService.MANUAL)).count());
        // what survives of the dailies is the newest two
        List<String> dailies = all.stream().filter(b -> b.kind().equals(BackupService.DAILY)).map(BackupService.BackupInfo::name).toList();
        assertEquals(List.of("expenses-20261219-100003-daily.db", "expenses-20261219-100002-daily.db"), dailies);
    }

    @Test void dailyBackupHappensOnceADayAndNotWhenDisabled() {
        BackupService svc = service(Clock.systemUTC(), true, 14, 10);
        svc.ensureDailyBackup();
        assertEquals(1, svc.list().size());
        assertEquals(BackupService.DAILY, svc.list().get(0).kind());
        svc.ensureDailyBackup();
        assertEquals(1, svc.list().size(), "a fresh backup exists, so no second one");

        Path other = dir.resolve("other");
        BackupService off = new BackupService(ds, Clock.systemUTC(), other.resolve("x.db").toString(), "", false, 14, 10, "");
        off.ensureDailyBackup();
        assertTrue(off.list().isEmpty());
    }

    @Test void aBackupBeforeAMigrationDoesNotCountAsTheDailyOne() {
        BackupService svc = service(Clock.systemUTC(), true, 14, 10);
        svc.backup(BackupService.PRE_MIGRATE);
        svc.ensureDailyBackup();
        assertEquals(1, svc.list().stream().filter(b -> b.kind().equals(BackupService.DAILY)).count());
    }

    @Test void backupsMadeBeforeKindsExistedAreListedAsManual() throws Exception {
        Files.createDirectories(dir.resolve("backups"));
        Files.copy(db, dir.resolve("backups").resolve("expenses-20261201-090000.db"));
        BackupService svc = service(Clock.systemUTC(), true, 14, 10);
        assertEquals(BackupService.MANUAL, svc.list().get(0).kind());
    }

    @Test void withAPassphraseTheBackupIsEncryptedAndRestorable() throws Exception {
        BackupService enc = new BackupService(ds, at("2026-12-19T10:15:30Z"), db.toString(), "", true, 14, 10, "correct horse");
        Path b = enc.backup(BackupService.MANUAL);
        assertEquals("expenses-20261219-101530-manual.db.enc", b.getFileName().toString());
        assertFalse(Files.exists(dir.resolve("backups").resolve("expenses-20261219-101530-manual.db")), "no plaintext copy is left");
        assertFalse(new String(Files.readAllBytes(b), java.nio.charset.StandardCharsets.ISO_8859_1).contains("SQLite format"));
        assertEquals(1, enc.list().size());
        Path back = dir.resolve("restored.db");
        BackupCrypto.decrypt(b, back, "correct horse".toCharArray());
        BackupService.verify(back);
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + back); ResultSet rs = c.createStatement().executeQuery("SELECT v FROM t")) {
            assertTrue(rs.next());
            assertEquals("hello", rs.getString(1));
        }
        assertThrows(java.io.IOException.class, () -> BackupCrypto.decrypt(b, dir.resolve("bad.db"), "wrong".toCharArray()));
    }

    /** The documented escape hatch: the file opens with the plain openssl command, no program of ours needed. */
    @Test void opensslCanDecryptIt() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(new ProcessBuilder("openssl", "version").start().waitFor() == 0);
        Path plain = dir.resolve("p.bin"), enc = dir.resolve("p.enc"), out = dir.resolve("p.out");
        Files.write(plain, "ledger bytes".getBytes());
        BackupCrypto.encrypt(plain, enc, "pw".toCharArray());
        Process p = new ProcessBuilder("openssl", "enc", "-d", "-aes-256-cbc", "-pbkdf2", "-iter", "600000", "-md", "sha256", "-pass", "pass:pw", "-in", enc.toString(), "-out", out.toString()).inheritIO().start();
        assertEquals(0, p.waitFor());
        assertEquals("ledger bytes", Files.readString(out));
    }
}
