-- Phase 6: notifications outbox. Safe to run more than once.

-- Notifications outbox (Phase 6). A stage change writes its email and webhook here IN THE SAME
-- TRANSACTION, so a notification can never be lost or sent for a change that rolled back.
-- A background sender delivers due rows, retrying with growing pauses. Rejection emails get the
-- same delay as the candidate portal (deliver_after), so an email never reveals it early.
CREATE TABLE IF NOT EXISTS outbox_events (
    id              BIGSERIAL PRIMARY KEY,
    channel         VARCHAR(10) NOT NULL CHECK (channel IN ('EMAIL', 'WEBHOOK')),
    application_id  INT NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
    payload         JSONB NOT NULL,
    deliver_after   TIMESTAMP NOT NULL,  -- also a lease: set into the future while a sender works on it
    attempts        INT NOT NULL DEFAULT 0,
    status          VARCHAR(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    last_error      VARCHAR(300),
    created_at      TIMESTAMP NOT NULL,
    sent_at         TIMESTAMP
);
-- The sender's question, "what is due?", reads only this small index.
CREATE INDEX IF NOT EXISTS idx_outbox_due ON outbox_events (deliver_after) WHERE status = 'PENDING';
