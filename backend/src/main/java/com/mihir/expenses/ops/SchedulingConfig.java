package com.mihir.expenses.ops;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on {@code @Scheduled} (used by the daily backup). */
@Configuration
@EnableScheduling
public class SchedulingConfig {}
