# 0001. Emails and webhooks go through a transactional outbox

- Status: Accepted
- Built in: pull request #6 (Phase 6, integrations)

## Context

When a recruiter moves a candidate, two things must happen outside our database: the candidate may
get an email (interview, offer, or a rejection after the 48-hour notice delay), and other systems get
a signed webhook. The mail server and the webhook receiver are not under our control: they can be
slow, down, or answer with an error.

Requirements:
- A recruiter's click must not wait for, or fail because of, the mail server.
- No notification for a stage change that rolled back; none lost for one that committed.
- Outages must heal by themselves, and someone must hear about a notification that never goes out.
- A rejection email must wait for the same notice delay as the portal.

## Options considered

1. **Send inside the request.** Simple. But the click waits for SMTP, a mail outage turns into a
   failed stage change, and if the transaction rolls back after the email was sent, the candidate
   was told about a change that never happened.
2. **Send in a background thread after the commit.** The click is fast. But a crash or restart
   between the commit and the send loses the email, and there is no record to retry from.
3. **Publish to RabbitMQ.** Durable once published. But publishing is a second system outside the
   database transaction: commit-then-publish can lose the message, publish-then-commit can send one
   for a change that rolled back (the "dual write" problem). Delaying a rejection by 48 hours is also
   awkward in a queue.
4. **Transactional outbox (chosen).** The stage change writes a row per notification to
   `outbox_events` in the **same transaction**. A background sender delivers due rows and records
   the result.
5. **Change data capture** (for example Debezium reading the database log). Robust at scale, but a
   whole extra platform to run for two kinds of message.

## Decision

Use a transactional outbox in Postgres. `OutboxDispatcher` runs every 5 seconds, claims due rows
with `FOR UPDATE SKIP LOCKED` and a 5-minute lease, sends them, and marks them SENT, or schedules a
retry (30 s, doubling, at most 1 hour apart, 8 tries), or marks them FAILED. A rejection email's row
is written with `deliver_after` 48 hours ahead.

## Consequences

- The click never waits for SMTP: a stage change took 0.04 s with the mail server stopped.
- Exactly the committed changes produce notifications.
- Several copies of the service can share the work without sending twice at the same time.
- **At-least-once, not exactly-once:** a crash between "sent" and "marked sent" sends it again.
  Webhooks carry an event id so receivers can ignore a repeat; a duplicate email is accepted.
- Notifications are delayed by up to the polling interval (5 s).
- The table holds personal data (name, email): finished rows are deleted after 30 days by a nightly
  job, and every row goes with its application when a candidate deletes their account.
- Failures need watching: metric `ats_notifications_total{channel,outcome}`, alerts
  `NotificationsRetrying` and `NotificationsFailed`, runbook entries.

## How we know it works

- Integration tests against a real mail server (Mailpit) and a webhook receiver: emails arrive,
  signatures verify, a rejection email waits for its delay.
- Unit tests for the retry schedule, permanent failures and the notice delay.
- Drill: mail server stopped, stage change still instant, email delivered on the first try after the
  mail server came back.
