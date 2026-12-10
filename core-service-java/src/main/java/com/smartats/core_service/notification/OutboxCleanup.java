package com.smartats.core_service.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Data retention for the outbox (docs/privacy.md): once a night, finished notifications older than
 * {@code app.notifications.retention} (30 days) are deleted. They are only kept that long so failures
 * can be looked into.
 */
@Component
public class OutboxCleanup {

    private static final Logger log = LoggerFactory.getLogger(OutboxCleanup.class);

    private final OutboxRepository outbox;
    private final Clock clock;
    private final Duration retention;

    public OutboxCleanup(OutboxRepository outbox, Clock clock,
                         @Value("${app.notifications.retention:30d}") Duration retention) {
        this.outbox = outbox;
        this.clock = clock;
        this.retention = retention;
    }

    @Scheduled(cron = "${app.notifications.cleanup-cron:0 30 3 * * *}") // 03:30 every night
    public int deleteOldNotifications() {
        int deleted = outbox.deleteFinishedBefore(LocalDateTime.now(clock).minus(retention));
        if (deleted > 0) {
            log.info("Deleted {} finished notification(s) older than {}", deleted, retention);
        }
        return deleted;
    }
}
