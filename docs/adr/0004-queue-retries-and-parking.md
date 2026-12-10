# 0004. Failed resumes wait in a retry queue, then are parked

- Status: Accepted
- Built in: pull request #4 (Phase 4, scalability and graceful failure)

## Context

After an upload, the Java service puts a message on RabbitMQ and the Python scorer reads the PDF,
scores it and saves the result. Things go wrong in two different ways:
- **Temporary:** the database restarts, a connection drops. Trying again later will work.
- **Permanent:** a corrupt PDF, a missing job, a malformed message. Trying again never helps, and a
  message that crashes the worker every time (a "poison message") can block everything behind it.

Requirements: never lose a resume; never block other resumes while one waits; never retry forever;
tell a person when a resume cannot be scored, and let them send it again once the cause is fixed.

## Options considered

1. **Retry inside the worker with a sleep.** Simple, but the worker is blocked while it sleeps, so
   one bad resume delays all the others.
2. **Reject and requeue at once.** Nothing blocks, but a failing message comes straight back in a
   tight loop, burning CPU and filling logs, forever.
3. **Drop failed messages.** No loops, but resumes are lost silently: the candidate's application
   would say "Scoring..." forever.
4. **A delayed retry queue, then a parked queue (chosen).**

## Decision

Three queues:
- `resume.parse.queue` (a quorum queue) holds new work.
- A temporary failure is republished to `resume.parse.retry`, which has a 10-second message TTL and
  dead-letters back to the main queue. A `retries` header counts attempts; after 5, the message is
  parked.
- A permanent failure is parked at once in `resume.parse.failed`, with the reason in a header, and
  the application is marked FAILED so the dashboard shows it.
- The quorum queue's delivery limit catches a message whose processing kills the worker: after
  repeated interruptions it is parked untouched.

The worker publishes before it acknowledges, so a crash in between delivers the message again
(at-least-once). Scoring is idempotent (same file, same result), so a repeat is harmless.
`replay_failed.py` sends parked messages back with a fresh start once the cause is fixed. A message
whose application was deleted by its candidate is not a failure: it is dropped with the outcome
`deleted`.

## Consequences

- One bad resume never blocks the others; temporary outages heal without anyone acting.
- Nothing is lost: a resume is scored, waiting, or parked with a reason.
- Someone must look at parked messages: alert `ResumesParkedAsFailed` and a runbook entry.
- Java and Python both declare these queues and their settings must match exactly, or RabbitMQ
  refuses the second declaration; a contract test on each side guards this.
- Not covered: an upload that could not reach RabbitMQ at all is marked FAILED but never enters a
  queue, so it cannot be replayed; the candidate uploads again.

## How we know it works

- Unit tests for each path: retry without sleeping, parked after the last retry, parked after two
  interruptions, permanent failure parked at once, replay, deleted application skipped.
- Drills: database down while scoring (scored once it was back); a poison message (parked with its
  reason, replayed, scored); RabbitMQ recreated with resumes queued (still there, then scored).
