# Runbook: Smart ATS

What to do when something goes wrong. Every alert in `monitoring/alerts.yml` links to its section
here. Each section answers three questions: **what it means**, **how to check**, **how to fix**.

All commands run from the project folder.

## On-call basics

| Severity | Meaning | Respond |
|---|---|---|
| **critical** | Users are affected right now: they cannot apply, or resumes are not being scored | Immediately |
| **warning** | Something is degrading or needs a person, but users are not blocked yet | Within working hours |

1. **Acknowledge.** Say you are on it, so two people do not fix the same thing at once.
2. **Stabilise first, investigate second.** A restart that brings the service back is a valid first step. Find the cause afterwards.
3. **Write down what you did**, with times, while you do it.
4. **After a critical alert**, write a short note: what happened, how users were affected, how it was fixed, and what will stop it happening again. Blame the system, not the person.

## Where to look

| Tool | Address | Use it for |
|---|---|---|
| Grafana dashboard | http://localhost:3000 (user `admin`, password `GRAFANA_ADMIN_PASSWORD` in `.env`) | The overview. The top row shows whether things are working. |
| Prometheus alerts | http://localhost:9090/alerts | Which alerts are firing or pending, and since when |
| Container health | `docker compose ps` | Each service shows `healthy`, `unhealthy` or `starting` |
| Logs | `docker compose logs --since 30m core-service resume-engine` | What happened, line by line (JSON) |
| RabbitMQ admin | http://localhost:15672 (user `ats_admin`) | Queue contents, consumers |

**Health from inside the containers.** These ports are deliberately not reachable from outside:

```sh
docker exec ats-core-service wget -qO- http://127.0.0.1:8081/actuator/health/readiness
docker exec ats-resume-engine python -c "import urllib.request as u; print(u.urlopen('http://127.0.0.1:8000/health/ready').read().decode())"
```

Each check names the part that is down, for example `"db":{"status":"DOWN"}` or `"queue":"DOWN"`.

### Follow one user's problem with a request ID

Every API response has an `X-Request-ID` header (in the browser: DevTools, Network, the request,
Headers). The same ID is on every log line about that request, in **both** services, including
the scoring of an uploaded resume:

```sh
docker compose logs core-service resume-engine | grep <request-id>
# e.g.  ... | grep 15d0902b-c0a2-465d-9b3e-9e601956b03d
```

Log lines carry a user **id**, never an email or name. To find who that is:
`docker exec ats-postgres psql -U ats_admin -d smart_ats_db -c "SELECT id, role FROM users WHERE id = 10;"`

---

## ServiceDown

**Means:** Prometheus has not reached `core-service`, `resume-engine` or `rabbitmq` for over a minute.

- `core-service` down: nobody can log in, apply or see candidates. **Critical.**
- `resume-engine` down: uploads still work, but nothing is scored. Resumes wait safely in the queue.
- `rabbitmq` down: uploads are saved but marked `FAILED`, because they cannot be queued. Scoring stops.

**Check**

```sh
docker compose ps                                  # running? healthy?
docker compose logs --tail 100 <service>           # the last thing it said
docker inspect -f '{{.State.ExitCode}} {{.State.OOMKilled}}' ats-<service>   # crashed? out of memory?
```

**Fix**

1. `docker compose up -d <service>` starts it again. Compose also restarts crashed services by itself (`restart: unless-stopped`).
2. If it keeps crashing, the log will say why. Common causes are a wrong setting in `.env`, the database being down, or running out of memory (see [JavaHeapNearlyFull](#javaheapnearlyfull)).
3. If `resume-engine` was down, waiting resumes are scored automatically once it is back. Nothing is lost.

## HighApiErrorRate

**Means:** more than 5% of API requests returned a server error (5xx) for 5 minutes. A 5xx is
our bug or an outage behind the API. Wrong passwords (401) and "not allowed" (403) are normal and
never counted here.

**Check**

1. Grafana, panel "Refused and failed requests, by status": which status codes, and since when.
2. Grafana, panel "Requests per second, by endpoint": is it one endpoint or all of them?
3. Find the errors and their request IDs:
   `docker compose logs --since 15m core-service | grep '"level":"ERROR"'`
4. Readiness (see [Where to look](#where-to-look)): is the database or RabbitMQ down?

**Fix**

- Database or RabbitMQ down: fix that first. The API recovers by itself.
- One endpoint failing after a deploy: roll back to the previous version, then investigate using the request IDs.

## SlowApi

**Means:** for 10 minutes, the slowest 5% of API requests took more than 2 seconds.

**Check**

1. Grafana, panel "p95 response time, by endpoint": one endpoint or all?
2. Grafana, panel "Database connections": requests waiting for a connection? See [DatabasePoolExhausted](#databasepoolexhausted).
3. Grafana, panel "Memory (heap)": near the limit? See [JavaHeapNearlyFull](#javaheapnearlyfull).
4. A sudden traffic jump in "Requests per second"?

**Fix:** depends on the cause above. For a single slow endpoint, find a slow request's ID in the
logs (`durationMs` on the request line) and look at what it did.

## ScoringStalled

**Means:** resumes are waiting in `resume.parse.queue`, and none has been processed for 10
minutes. The scorer is stuck, disconnected or down. Candidates see "Applied" with no progress.
**Critical.**

**Check**

```sh
docker compose ps resume-engine
docker compose logs --since 20m resume-engine
```

- Its readiness says `"queue":"DOWN"`: it lost its RabbitMQ connection. It retries every 3 seconds by itself. Check that RabbitMQ is up.
- `"database":"DOWN"`: it cannot save scores. Check Postgres.
- In the RabbitMQ admin page, under Queues, look at `resume.parse.queue`. **Consumers = 0** means nothing is listening.

**Fix:** `docker compose restart resume-engine`. Waiting resumes are then scored in order, and
nothing is lost: messages are only removed after they are processed.

## ResumeQueueBacklog

**Means:** more than 20 resumes have been waiting for 10 minutes. Scoring works but is slower
than uploads (compare with [ScoringStalled](#scoringstalled), where nothing moves).

**Check:** Grafana, panels "Resumes processed" and "Scoring time (p95)". Is each resume slower
than usual (very large PDFs), or are there simply more uploads?

**Fix:** it usually drains by itself once the burst is over. If it keeps growing, the worker
needs more capacity. Running more workers is planned for Phase 4.

## ResumesParkedAsFailed

**Means:** at least one resume could never be scored and was moved to `resume.parse.failed`.
Either it was permanently broken (not a real PDF, file missing, job deleted), or it failed 5
times in a row. Its application shows parse status `FAILED`, so the recruiter knows to open the
resume by hand.

**Check:** in the RabbitMQ admin page, open Queues, then `resume.parse.failed`, then **Get messages**,
and set **Ack mode** to *Nack message requeue true*, so the messages are only viewed, not removed.
The `error` header says why each one failed, and `x-request-id` lets you find its logs.

**Fix**

- Broken files: nothing to fix in the system. The recruiter reviews the resume by hand.
- Many failures with the same temporary cause (for example, the database was down for a long time): fix the cause, then ask the candidates to re-upload. A one-click "retry failed resumes" tool is planned for Phase 4.

## ResumesNotQueued

**Means:** uploads were saved, but Java could not hand them to RabbitMQ, so they were marked
`FAILED` instead of being lost silently.

**Check:** is RabbitMQ up? Run `docker compose ps rabbitmq`, then `docker compose logs --since 15m core-service | grep "Could not queue"`.

**Fix:** bring RabbitMQ back (see [ServiceDown](#servicedown)). New uploads then work again.
Applications already marked `FAILED` need the candidate to re-upload; this is the same Phase 4
retry tool as above.

## PossiblePasswordGuessing

**Means:** more than 20 failed or blocked logins in 10 minutes. That can be someone trying
passwords, or one confused user, or a broken client that keeps retrying.

**What already protects you:** the login rate limiter. After 5 wrong passwords for one account
from one address, that pair is locked for 15 minutes; after 20 failures from one address, that
address is locked for every account. Locked attempts get HTTP 429 with a `Retry-After` header,
even with the right password, and show up as `outcome="blocked"`. So this alert usually means
"an attack is happening and is being stopped", not "an attack is succeeding".

**Check**

```sh
docker compose logs --since 15m core-service | grep -E '"Login (failed|blocked)'
```

Look at the timing. Many attempts per second point to a script; a few per minute point to a person.
On the dashboard, the "Logins" chart splits success, failure and blocked.

**Fix**

- One real user locked out: it ends by itself after 15 minutes. Restarting `core-service` also
  clears all locks (they live in memory), but only do that if the user cannot wait.
- An attack that keeps going: block the source address at the network level.
- Limits are set with `LOGIN_MAX_FAILURES_PER_ACCOUNT`, `LOGIN_MAX_FAILURES_PER_ADDRESS` and
  `LOGIN_WINDOW_MINUTES` on the `core-service` container.
- Known limit: locks are per container. With several `core-service` copies, each counts on its
  own; a shared store (such as Redis) would be needed then.

## JavaHeapNearlyFull

**Means:** the Java service has used over 90% of its memory for 10 minutes. If it reaches 100%
it stops responding or crashes.

**Check:** Grafana, panel "Memory (heap)". Is it a slow climb that never comes back down (a
memory leak), or a plateau under load?

**Fix:** `docker compose restart core-service` buys time, and logged-in users stay logged in,
because login is a signed cookie. If it climbs again, report it as a bug with the graph attached.

## DatabasePoolExhausted

**Means:** for 5 minutes, requests have had to wait for a free database connection (the pool
has 10). The API gets slow, then fails.

**Check:** Grafana, panel "Database connections". Is "in use" stuck at the maximum? Is Postgres
itself slow or down?

```sh
docker exec ats-postgres psql -U ats_admin -d smart_ats_db -c "SELECT state, count(*) FROM pg_stat_activity GROUP BY state;"
```

**Fix:** if Postgres is down, restart it (`docker compose up -d postgres`). If queries are stuck,
restarting `core-service` releases its connections.

---

## Maintenance notes

- **Editing the dashboard:** change `monitoring/grafana/dashboards/smart-ats-overview.json` in git, not in the Grafana UI (UI edits are blocked). Then run `docker compose restart grafana`. On Windows, Grafana does not notice file changes by itself.
- **Editing alerts:** change `monitoring/alerts.yml`, add or adjust a case in `monitoring/alerts.test.yml`, and run the tests before committing:
  ```sh
  docker run --rm -v "$PWD/monitoring:/m:ro" -w /m --entrypoint /bin/promtool prom/prometheus:v3.7.3 test rules alerts.test.yml
  ```
  Then run `docker compose restart prometheus`. CI runs the same tests on every pull request.
- **Changing the database password:** Postgres stores the password *inside* the database. `POSTGRES_PASSWORD` in `.env` is only read when a new, empty database is created. To change it on an existing one:
  1. Put the new value in `.env` as `POSTGRES_PASSWORD`.
  2. Change it inside the database:
     ```sh
     docker exec -it ats-postgres psql -U ats_admin -d smart_ats_db -c "ALTER USER ats_admin WITH PASSWORD '<new password>';"
     ```
  3. Run `docker compose up -d`. The services restart with the new value.

  Do not test a password from inside the Postgres container: connections from 127.0.0.1 there are trusted without one. Test from another container instead (`docker run --rm --network smart-ats-platform_ats-network -e PGPASSWORD=... postgres:17-alpine psql -h postgres -U ats_admin -d smart_ats_db -c "select 1"`).
- **Changing the RabbitMQ password:** update `RABBITMQ_PASSWORD` in `.env`, then run `docker exec ats-rabbitmq rabbitmqctl change_password ats_admin '<new password>'` and `docker compose up -d`.
- **Alerts are shown, not sent.** They appear at http://localhost:9090/alerts and as "Alerts firing" on the dashboard. Sending them by email or webhook is planned for Phase 6.
