package com.smartats.core_service.notification;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

/** The notifications outbox (table outbox_events). See database/init.sql for why it exists. */
@Repository
public class OutboxRepository {

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Queues a notification. Call it inside the transaction that made the change it reports. */
    public void add(String channel, int applicationId, String payloadJson, LocalDateTime deliverAfter,
                    LocalDateTime now) {
        jdbc.sql("""
                INSERT INTO outbox_events (channel, application_id, payload, deliver_after, created_at)
                VALUES (:channel, :applicationId, CAST(:payload AS jsonb), :deliverAfter, :now)
                """)
                .param("channel", channel)
                .param("applicationId", applicationId)
                .param("payload", payloadJson)
                .param("deliverAfter", deliverAfter)
                .param("now", now)
                .update();
    }

    /**
     * Takes up to {@code limit} due notifications for this sender. Each claimed row's deliver_after
     * moves to {@code leaseUntil}: if this sender dies mid-delivery, the row becomes due again then
     * (at-least-once delivery). SKIP LOCKED lets several copies of the service share the work
     * without ever taking the same row.
     */
    public List<OutboxEvent> claimDue(LocalDateTime now, LocalDateTime leaseUntil, int limit) {
        return jdbc.sql("""
                UPDATE outbox_events SET deliver_after = :leaseUntil, attempts = attempts + 1
                WHERE id IN (SELECT id FROM outbox_events
                             WHERE status = 'PENDING' AND deliver_after <= :now
                             ORDER BY deliver_after
                             LIMIT :limit
                             FOR UPDATE SKIP LOCKED)
                RETURNING id, channel, application_id, payload::text AS payload, attempts
                """)
                .param("now", now)
                .param("leaseUntil", leaseUntil)
                .param("limit", limit)
                .query((rs, row) -> new OutboxEvent(rs.getLong("id"), rs.getString("channel"),
                        rs.getInt("application_id"), rs.getString("payload"), rs.getInt("attempts")))
                .list();
    }

    /**
     * Drops a rejection email that has not been sent yet (a recruiter overruled the rejection).
     * One already sent cannot be taken back, so only PENDING rows go.
     */
    public int cancelPendingRejection(int applicationId) {
        return jdbc.sql("""
                DELETE FROM outbox_events
                WHERE application_id = :applicationId AND channel = 'EMAIL' AND status = 'PENDING'
                  AND payload->>'toStage' = 'REJECTED'
                """)
                .param("applicationId", applicationId)
                .update();
    }

    public void markSent(long id, LocalDateTime now) {
        jdbc.sql("UPDATE outbox_events SET status = 'SENT', sent_at = :now, last_error = NULL WHERE id = :id")
                .param("now", now).param("id", id).update();
    }

    public void retryLater(long id, LocalDateTime when, String error) {
        jdbc.sql("UPDATE outbox_events SET deliver_after = :when, last_error = :error WHERE id = :id")
                .param("when", when).param("error", shorten(error)).param("id", id).update();
    }

    public void markFailed(long id, String error) {
        jdbc.sql("UPDATE outbox_events SET status = 'FAILED', last_error = :error WHERE id = :id")
                .param("error", shorten(error)).param("id", id).update();
    }

    /**
     * Deletes finished rows (SENT or FAILED) created before {@code cutoff}: a sent email's payload holds
     * the candidate's name and address, and there is no reason to keep it. PENDING rows are never
     * deleted, not even old ones (a rejection email waiting out its notice delay is still needed).
     */
    public int deleteFinishedBefore(LocalDateTime cutoff) {
        return jdbc.sql("DELETE FROM outbox_events WHERE status IN ('SENT', 'FAILED') AND created_at < :cutoff")
                .param("cutoff", cutoff)
                .update();
    }

    private static String shorten(String error) {
        return error == null || error.length() <= 300 ? error : error.substring(0, 300);
    }
}
