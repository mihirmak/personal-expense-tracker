package com.mihir.expenses.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration
public class DbConfig {

    /** One connection for everything: SQLite has a single writer, so this avoids SQLITE_BUSY. */
    @Bean
    DataSource dataSource(@Value("${tracker.db-path}") String dbPath) throws Exception {
        Path p = Path.of(dbPath);
        if (p.getParent() != null) Files.createDirectories(p.getParent());
        HikariConfig c = new HikariConfig();
        c.setJdbcUrl("jdbc:sqlite:" + p + "?foreign_keys=on&busy_timeout=5000&journal_mode=WAL");
        c.setMaximumPoolSize(1);
        c.setPoolName("sqlite");
        return new HikariDataSource(c);
    }

    @Bean
    JdbcClient jdbcClient(DataSource ds) { return JdbcClient.create(ds); }
}
