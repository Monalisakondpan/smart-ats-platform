package com.smartats.core_service.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * The one clock the services read "now" from. Tests pass a fixed clock instead, so time-based
 * rules (such as the delayed rejection notice) are tested without waiting.
 */
@Configuration
public class TimeConfig {

    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone(); // the same zone as the LocalDateTime values in the database
    }
}
