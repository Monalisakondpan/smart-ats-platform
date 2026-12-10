# Integrations

Smart ATS talks to the outside world in three ways: a **CSV export** for spreadsheets and other HR
systems, **emails** to candidates, and a **webhook** for systems that want to react to hiring
decisions (Slack bots, HRIS, analytics).

## CSV export

`GET /api/applications/job/{jobId}/export` (recruiter, own jobs only; the dashboard's
**⬇ Export CSV** button). All candidates of the job, best match first:

```
Rank,Candidate,Email,Stage,Match score,Scoring status,Skills found,Applied at
1,Rahul Verma,rahul@example.com,INTERVIEW,87.50,DONE,Java; Spring Boot; Docker,2026-12-01T10:15:30
```

- RFC 4180: fields with commas, quotes or line breaks are quoted. UTF-8 with a byte order mark, so
  Excel shows names like "Zoë" correctly.
- **CSV injection is defused:** a field starting with `=`, `+`, `-` or `@` gets a leading `'`, so a
  candidate who types `=HYPERLINK(...)` as their name cannot run a formula in the recruiter's spreadsheet.
- `Cache-Control: no-store`: the file holds personal data, so browsers and proxies must not keep a copy.

## Emails to candidates

| Stage | Email | When |
|---|---|---|
| Interview | "Interview invitation: {job}" | Within seconds |
| Offer | "Offer: {job}" | Within seconds |
| Rejected | "Your application for {job}" | After `REJECTION_NOTICE_DELAY` (48 h), the same moment the portal shows it |
| Screening | none (an internal step) | |

Plain text, no tracking pixels or links other than the portal. In Docker every email goes to
**Mailpit**, a test mail server that keeps them: open **http://localhost:8025** to read them. Nothing
reaches a real inbox. For production, point `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT` (and
`SPRING_MAIL_USERNAME` / `SPRING_MAIL_PASSWORD`) at a real SMTP service.

## Webhook

Set `WEBHOOK_URL` and `WEBHOOK_SECRET` (16+ characters) in `.env`. Every stage change is then
POSTed as JSON:

```json
{
  "id": "7cd798c5-69c3-417c-b516-91a7a0da1831",
  "type": "application.stage_changed",
  "occurredAt": "2026-12-10T12:36:21.340937733Z",
  "data": {"applicationId": 41893, "jobId": 1, "jobTitle": "Backend Software Engineer",
           "fromStage": "SCREENING", "toStage": "INTERVIEW"}
}
```

No names or email addresses: another system gets ids and stages only (least privilege) and can ask
the API for more with its own credentials.

| Header | Meaning |
|---|---|
| `X-SmartATS-Event-Id` | The event's id. Delivery is at-least-once, so ignore an id you have already processed |
| `X-SmartATS-Timestamp` | Unix seconds when it was sent |
| `X-SmartATS-Signature` | `sha256=` + HMAC-SHA256 of `timestamp + "." + body`, with the shared secret |

**Check the signature before trusting a message** (Python):

```python
import hashlib, hmac, time

def is_genuine(secret: bytes, timestamp: str, body: bytes, signature: str) -> bool:
    if abs(time.time() - int(timestamp)) > 300:   # older than 5 minutes: maybe replayed
        return False
    expected = "sha256=" + hmac.new(secret, timestamp.encode() + b"." + body, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, signature)  # constant time: no timing leaks
```

Answer with any 2xx. A 5xx or 429 is retried; any other 4xx means "your request is wrong" and is not
retried. Redirects are never followed. If `WEBHOOK_URL` is set without a proper secret, the service
refuses to start rather than send unsigned events.

## How delivery works: the outbox

A stage change does not send anything itself. In the **same database transaction** as the change,
it writes each notification to the `outbox_events` table. A background sender
([OutboxDispatcher](../core-service-java/src/main/java/com/smartats/core_service/notification/OutboxDispatcher.java))
then delivers due rows every 5 seconds.

| Property | Why |
|---|---|
| A recruiter never waits for the mail server | Moving a candidate took 0.04 s with the mail server stopped |
| No notification for a change that rolled back, none lost for one that committed | Same transaction |
| Outages heal by themselves | Retries after 30 s, 1, 2, 4 ... minutes (max 1 h apart), 8 tries; drill: mail server stopped, email sent on the try after it came back |
| Rejection emails respect the notice delay | The row's `deliver_after` is set 48 h ahead |
| Several copies of the service can share the work | Rows are claimed with `FOR UPDATE SKIP LOCKED` and a 5-minute lease |
| Someone hears when it fails for good | Metric `ats_notifications_total{channel,outcome}`, alerts `NotificationsRetrying` and `NotificationsFailed`, [runbook](runbook.md#notificationsfailed) |

At-least-once means a crash between "sent" and "marked sent" can send a message twice; the event id
lets webhook receivers ignore the repeat.

Delivered and failed rows keep the email payload (candidate name and address), so a nightly job
deletes them 30 days after they finish (`NOTIFY_RETENTION`, see [privacy.md](privacy.md)). Why an
outbox at all: [ADR 0001](adr/0001-transactional-outbox.md).
