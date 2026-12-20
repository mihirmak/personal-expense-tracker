package com.mihir.expenses.ops;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Flyway runs on every start-up against the only copy of the data, and some migrations rebuild tables or re-key rows.
 * So when a database that already has data has pending migrations, take a verified backup first. A failed backup
 * stops start-up: better not to migrate than to migrate without a way back.
 *
 * <p>{@code tracker.flyway-repair=true} (env {@code TRACKER_FLYWAY_REPAIR=true}) re-records the checksums of migrations
 * that were already applied. Needed once on a database created before V2/V5/V6 had their personal data removed for the
 * public repository: the data is already in your database, only the files changed. A backup is taken first.
 */
@Configuration
public class MigrationBackupConfig {
    @Bean
    FlywayMigrationStrategy backupBeforeMigrating(BackupService backups, @Value("${tracker.flyway-repair:false}") boolean repair) {
        return flyway -> {
            var info = flyway.info();
            if (info.applied().length > 0 && (repair || info.pending().length > 0)) backups.backup(BackupService.PRE_MIGRATE);
            if (repair) flyway.repair();
            flyway.migrate();
        };
    }
}
