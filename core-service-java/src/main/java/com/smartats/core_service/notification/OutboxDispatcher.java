package com.smartats.core_service.notification;

import com.smartats.core_service.observability.AtsMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Delivers due outbox rows every few seconds. A delivery that fails for a reason that may pass
 * (mail server down, webhook 5xx) is retried after 30 s, 1 min, 2 min, ... up to 1 hour apart;
 * after {@link #MAX_ATTEMPTS} tries, or at once for a permanent failure, the row is marked FAILED,
 * counted (alert NotificationsFailing) and logged. Logs carry ids, never email addresses.
 */
@Component
@ConditionalOnProperty(name = "app.notifications.dispatcher.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxDispatcher {

    static final int MAX_ATTEMPTS = 8;
    static final int BATCH = 20;
    /** How long a claimed row stays out of other senders' hands. Longer than any delivery takes. */
    static final Duration LEASE = Duration.ofMinutes(5);

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);

    private final OutboxRepository outbox;
    private final EmailSender email;
    private final WebhookSender webhook;
    private final JsonMapper json;
    private final AtsMetrics metrics;
    private final Clock clock;

    public OutboxDispatcher(OutboxRepository outbox, EmailSender email, WebhookSender webhook, JsonMapper json,
                            AtsMetrics metrics, Clock clock) {
        this.outbox = outbox;
        this.email = email;
        this.webhook = webhook;
        this.json = json;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.notifications.poll-interval:5s}",
            initialDelayString = "${app.notifications.poll-interval:5s}")
    public void deliverDue() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<OutboxEvent> due = outbox.claimDue(now, now.plus(LEASE), BATCH);
        for (OutboxEvent event : due) {
            deliver(event);
        }
    }

    void deliver(OutboxEvent event) {
        String channel = event.channel().toLowerCase();
        try {
            JsonNode payload = json.readTree(event.payload());
            if (OutboxEvent.EMAIL.equals(event.channel())) {
                email.send(payload);
            } else {
                webhook.send(payload.path("id").asString(""), event.payload());
            }
            outbox.markSent(event.id(), LocalDateTime.now(clock));
            metrics.notification(channel, "sent");
            log.info("Notification {} ({}) for application {} delivered", event.id(), channel,
                    event.applicationId());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            retryOrGiveUp(event, channel, e);
        } catch (PermanentDeliveryException e) {
            giveUp(event, channel, e.getMessage());
        } catch (Exception e) { // mail server down, timeout, webhook 5xx/429: may pass
            retryOrGiveUp(event, channel, e);
        }
    }

    private void retryOrGiveUp(OutboxEvent event, String channel, Exception e) {
        String error = e.getClass().getSimpleName() + ": " + e.getMessage();
        if (event.attempts() >= MAX_ATTEMPTS) {
            giveUp(event, channel, error);
            return;
        }
        LocalDateTime next = LocalDateTime.now(clock).plus(backoff(event.attempts()));
        outbox.retryLater(event.id(), next, error);
        metrics.notification(channel, "retry");
        log.warn("Notification {} ({}) for application {} failed (try {}), retrying at {}: {}", event.id(), channel,
                event.applicationId(), event.attempts(), next, e.getClass().getSimpleName());
    }

    private void giveUp(OutboxEvent event, String channel, String error) {
        outbox.markFailed(event.id(), error);
        metrics.notification(channel, "failed");
        log.error("Notification {} ({}) for application {} FAILED after {} try/tries: {}", event.id(), channel,
                event.applicationId(), event.attempts(), error);
    }

    /** 30 s after the 1st try, then doubling: 1 min, 2 min, ... at most 1 hour. */
    public static Duration backoff(int attempts) {
        long seconds = 30L << Math.min(attempts - 1, 7);
        return Duration.ofSeconds(Math.min(seconds, 3600));
    }
}
