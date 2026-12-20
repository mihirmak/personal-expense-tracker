package com.mihir.expenses.classify;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Pairs the redemptions already in the database (after the migration has run). Idempotent. */
@Component
public class RedemptionPairingStartup implements ApplicationRunner {
    private final JdbcClient jdbc;
    public RedemptionPairingStartup(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public void run(ApplicationArguments args) {
        for (Long user : jdbc.sql("SELECT id FROM users").query(Long.class).list()) RedemptionPairing.autoPair(jdbc, user);
    }
}
