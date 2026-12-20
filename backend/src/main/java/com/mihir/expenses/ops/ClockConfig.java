package com.mihir.expenses.ops;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one source of "now" for business code. Inject {@link Clock} instead of calling {@code LocalDate.now()},
 * so tests can pin the date and "today" always means the user's day, not the JVM's default.
 */
@Configuration
public class ClockConfig {
    /** Zone defaults to the machine's own; set {@code tracker.zone} (e.g. Asia/Kolkata) to override. */
    @Bean
    Clock clock(@Value("${tracker.zone:}") String zone) {
        return Clock.system(zone == null || zone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(zone.trim()));
    }
}
