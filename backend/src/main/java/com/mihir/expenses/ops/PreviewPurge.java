package com.mihir.expenses.ops;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * G-DATA-03: an upload that was previewed and never committed keeps its full parsed rows (narrations included) in
 * {@code preview_json} for ever. This removes previews and failed uploads older than {@code tracker.preview.retention-days}.
 * It never touches an import that has produced anything (transactions, valuations, card statements, PPF entries), so a
 * committed import is safe even if its status were ever wrong.
 */
@Service
public class PreviewPurge {
    private static final Logger log = LoggerFactory.getLogger(PreviewPurge.class);

    static final String PURGE_BANK =
        "DELETE FROM statement_imports WHERE status IN ('previewed','failed') " +
        "AND created_at < strftime('%Y-%m-%dT%H:%M:%fZ', :now, :age) " +
        "AND NOT EXISTS (SELECT 1 FROM transactions t WHERE t.import_id = statement_imports.id) " +
        "AND NOT EXISTS (SELECT 1 FROM investment_valuations v WHERE v.import_id = statement_imports.id) " +
        "AND NOT EXISTS (SELECT 1 FROM card_statements c WHERE c.import_id = statement_imports.id)";
    static final String PURGE_PPF =
        "DELETE FROM ppf_imports WHERE status = 'previewed' " +
        "AND created_at < strftime('%Y-%m-%dT%H:%M:%fZ', :now, :age) " +
        "AND NOT EXISTS (SELECT 1 FROM ppf_entries e WHERE e.import_id = ppf_imports.id)";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final int retentionDays;

    public PreviewPurge(JdbcClient jdbc, Clock clock, @Value("${tracker.preview.retention-days:30}") int retentionDays) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.retentionDays = retentionDays;
    }

    /** Removes stale previews; returns how many uploads were removed (0 when retention is switched off with a value ≤ 0). */
    public int purge() {
        if (retentionDays <= 0) return 0;
        String now = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS).toString();
        String age = "-" + retentionDays + " days";
        int n = jdbc.sql(PURGE_BANK).param("now", now).param("age", age).update()
              + jdbc.sql(PURGE_PPF).param("now", now).param("age", age).update();
        if (n > 0) log.info("Removed {} stale import previews older than {} days", n, retentionDays);
        return n;
    }

    @Scheduled(initialDelayString = "${tracker.preview.initial-delay-ms:300000}", fixedDelayString = "${tracker.preview.interval-ms:21600000}")
    void scheduled() {
        try {
            purge();
        } catch (RuntimeException e) {
            log.warn("Preview purge failed (will retry later)", e);
        }
    }
}
