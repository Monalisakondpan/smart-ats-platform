package com.smartats.core_service.notification;

/** One claimed outbox row: what to deliver, on which channel, and how many tries so far (this one included). */
public record OutboxEvent(long id, String channel, int applicationId, String payload, int attempts) {

    public static final String EMAIL = "EMAIL";
    public static final String WEBHOOK = "WEBHOOK";
}
