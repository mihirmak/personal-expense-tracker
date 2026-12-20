package com.mihir.expenses.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Abandoned previews go after the retention period; anything that produced data, or is recent, stays. */
class PreviewPurgeTest {
    @TempDir Path dir;
    JdbcClient jdbc;
    static final String OLD = "2026-10-01T10:00:00.000Z", NEW = "2026-12-10T10:00:00.000Z";

    @BeforeEach void schema() {
        jdbc = JdbcClient.create(new SingleConnectionDataSource("jdbc:sqlite:" + dir.resolve("t.db"), true));
        for (String ddl : List.of(
            "CREATE TABLE statement_imports (id INTEGER PRIMARY KEY, status TEXT, created_at TEXT)",
            "CREATE TABLE transactions (id INTEGER PRIMARY KEY, import_id INTEGER)",
            "CREATE TABLE investment_valuations (id INTEGER PRIMARY KEY, import_id INTEGER)",
            "CREATE TABLE card_statements (id INTEGER PRIMARY KEY, import_id INTEGER)",
            "CREATE TABLE ppf_imports (id INTEGER PRIMARY KEY, status TEXT, created_at TEXT)",
            "CREATE TABLE ppf_entries (id INTEGER PRIMARY KEY, import_id INTEGER)")) jdbc.sql(ddl).update();
    }

    PreviewPurge purge(int days) {
        return new PreviewPurge(jdbc, Clock.fixed(Instant.parse("2026-12-19T14:00:00Z"), ZoneOffset.UTC), days);
    }

    void imp(int id, String status, String created) {
        jdbc.sql("INSERT INTO statement_imports VALUES (?,?,?)").params(id, status, created).update();
    }

    long count(String table) { return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single(); }

    @Test void removesOnlyStaleUploadsThatProducedNothing() {
        imp(1, "previewed", OLD);          // abandoned: goes
        imp(2, "failed", OLD);             // failed: goes
        imp(3, "previewed", NEW);          // recent: stays
        imp(4, "committed", OLD);          // committed: stays
        imp(5, "previewed", OLD);          // has a transaction: stays, whatever its status says
        jdbc.sql("INSERT INTO transactions (import_id) VALUES (5)").update();
        imp(6, "previewed", OLD);          // has a card statement: stays
        jdbc.sql("INSERT INTO card_statements (import_id) VALUES (6)").update();
        assertEquals(2, purge(30).purge());
        assertEquals(List.of(3L, 4L, 5L, 6L), jdbc.sql("SELECT id FROM statement_imports ORDER BY id").query(Long.class).list());
    }

    @Test void ppfPreviewsFollowTheSameRule() {
        jdbc.sql("INSERT INTO ppf_imports VALUES (1,'previewed',?)").param(OLD).update();
        jdbc.sql("INSERT INTO ppf_imports VALUES (2,'previewed',?)").param(OLD).update();
        jdbc.sql("INSERT INTO ppf_entries (import_id) VALUES (2)").update();
        jdbc.sql("INSERT INTO ppf_imports VALUES (3,'committed',?)").param(OLD).update();
        assertEquals(1, purge(30).purge());
        assertEquals(2, count("ppf_imports"));
    }

    @Test void aRetentionOfZeroSwitchesItOff() {
        imp(1, "previewed", OLD);
        assertEquals(0, purge(0).purge());
        assertEquals(1, count("statement_imports"));
    }

    @Test void runningTwiceIsHarmless() {
        imp(1, "previewed", OLD);
        assertEquals(1, purge(30).purge());
        assertEquals(0, purge(30).purge());
    }
}
