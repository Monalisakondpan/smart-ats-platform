package com.smartats.core_service.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on @Scheduled jobs (the notifications outbox sender). */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
