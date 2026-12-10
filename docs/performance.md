# Performance and load testing

What the system handles on one machine, where it breaks, and why. Measured on 10 December 2026.

## Summary

| | Result |
|---|---|
| Browsing (job board, ranked candidates) | **3,836 requests/s** with 0 errors, p95 3.5 ms |
| Mixed traffic incl. 64 sign-ups + uploads per second | **2,107 requests/s** with 0 errors, p95 13 ms |
| Breaking point | ~128 sign-ups per second: bcrypt uses all CPU and every request slows down (p95 4.9 s) |
| Resume scoring, 2 workers (default) | **~360 resumes/s**, up from ~131/s after reusing database connections |

## Setup

- One laptop, Docker Desktop (WSL2): 14 CPU cores and 8 GB RAM for all containers.
- The whole stack from `docker-compose.yml`, one copy of each service.
- [k6](https://k6.io) 1.4.2, run as a container in the same Docker network, so it calls
  `core-service:8080` directly. k6 shares the same CPUs, so the real limits are somewhat higher.
- A small one-page PDF resume (`loadtest/resume.pdf`). Real resumes are bigger: scoring numbers
  are an upper bound.
- The test has its own recruiter and job (`loadtest/setup.sql`), so real dashboards are not flooded.

## API load test

[`loadtest/api-load.js`](../loadtest/api-load.js) sends three kinds of traffic at a fixed rate
each. A fixed *arrival rate* matters: with a fixed number of users, a slow server would receive
fewer requests and hide its own slowness.

| Scenario | Rate at 1× | What it does |
|---|---|---|
| browse | 50/s | `GET /api/jobs?page=…&size=10` (public) |
| recruiter | 10/s | `GET /api/applications/job/{id}?page=0&size=20` (logged in) |
| apply | 2/s | sign up (bcrypt) → upload a PDF (file + database + queue) → `GET /applications/mine` |

Each level ran for one minute. Pass marks: under 1% errors; p95 under 300 ms (browse),
500 ms (recruiter) and 1 s (upload, sign-up).

| Load | Requests/s | Errors | Job board p50 / p95 / p99 | Recruiter p95 | Upload p95 | Sign-up p50 / p95 |
|---|---|---|---|---|---|---|
| 1× | 66 | 0% | 2.4 / 4.3 / 6.4 ms | 10.7 ms | 12.1 ms | – |
| 2× | 132 | 0% | 1.3 / 2.1 / 2.9 ms | 4.8 ms | 7.9 ms | – |
| 4× | 264 | 0% | 1.0 / 1.9 / 2.8 ms | 4.6 ms | 6.9 ms | – |
| 8× | 527 | 0% | 0.8 / 1.5 / 2.0 ms | 3.8 ms | 5.7 ms | – |
| 16× | 1,054 | 0% | 0.9 / 1.4 / 2.7 ms | 4.1 ms | 5.8 ms | 57 / 65 ms |
| 32× | 2,107 | 0% | 1.3 / 13.1 / 44.5 ms | 24.5 ms | 28.5 ms | 68 / 102 ms |
| **64×** | **976** (of 4,200 asked) | 0% | **2,243 / 4,856 / 5,529 ms** | 5,227 ms | 5,278 ms | 3,519 / 5,367 ms |
| 64×, sign-ups kept at 2/s | 3,836 | 0% | 1.2 / 3.5 / 10.4 ms | 8.6 ms | – | 112 ms (p95) |

(Sign-up times were only recorded from 16× on.) Latency *falls* from 1× to 8× because Java
compiles the busiest code paths to machine code after a while (JIT warm-up).

### Finding 1: a flood of sign-ups is the breaking point

At 64× the service did not slow down gradually: it **collapsed**, handling fewer requests than at
32×. The Java service was at 741% CPU. 64× means 128 sign-ups per second, and each sign-up hashes
the password with bcrypt (cost 10, about 60 ms of CPU, slow on purpose so stolen hashes are slow
to crack): about 7.7 cores of pure hashing. Every other request waited for CPU and threads.

The proof is the last row: the same 64× browsing load with only 2 sign-ups per second ran at
3,836 requests/s with a 3.5 ms p95. Reading is cheap (indexed, paginated queries); hashing is not.

**Options, not built yet:**

- *Bulkhead:* allow only a few password hashes at once (for example a semaphore of half the
  cores). Extra sign-ups wait or get "busy, try again" (503), and browsing stays fast.
- *Rate-limit sign-ups* per address, like logins.
- *Scale out:* several `core-service` copies behind a load balancer (the login lock would then
  need a shared store, see the runbook).
- Not an option: lowering the bcrypt cost. That trades password safety for speed.

### Finding 2 (smaller): RabbitMQ and Postgres

At 32×, RabbitMQ used 117% CPU (quorum queues write every message to disk) and Postgres 199%.
Both were still fine, but they would be the next limits after sign-ups.

## Scoring throughput

[`loadtest/scoring_throughput.py`](../loadtest/scoring_throughput.py) queues 500 resumes at
once and times how long the worker takes to finish them. Two runs per setting.

| Workers (`SCORING_WORKERS`) | Before | After reusing connections |
|---|---|---|
| 1 | 64/s | **230/s** (3.6×) |
| 2 (default) | 131/s | **360/s** (2.7×) |
| 4 | 220/s | **450/s** (2.0×) |

### Finding 3: a new database connection for every resume (fixed)

Python threads cannot run Python code in parallel (the GIL), yet 2 workers were twice as fast
as 1. So the time was mostly *waiting*, not computing. Measured, per resume with one worker:

| Part | Time |
|---|---|
| Open a database connection | 4.6 ms |
| Save the score (Postgres waits until it is on disk) | ~5 ms |
| Read the PDF | 0.5 ms |
| Hand-off with RabbitMQ (confirm, receive the next) | ~3.3 ms |
| **Total** | **~14.7 ms** |

The worker now keeps its connections open and reuses them (`db_cursor` in
`resume-engine-python/main.py`). A reused connection is pinged first (~0.2 ms), so one that died
when the database restarted is replaced instead of failing a resume; this was tested by restarting
Postgres under load. The gain is bigger than the 4.6 ms alone, because a fresh connection also
starts "cold": Postgres starts a new process for it and looks up table details again.

More workers still help, but less each time (2.0× for 4 workers): the database's disk writes and
the RabbitMQ hand-off are now the larger share.

## How to run it

With the stack running (`docker compose up -d`):

```sh
# 1. Test data: a recruiter and a job of its own. Prints the job id.
docker exec -i ats-postgres psql -U ats_admin -d smart_ats_db -tA < loadtest/setup.sql

# 2. API load test. RATE multiplies the load; APPLY_RATE sets sign-ups per second on their own.
docker run --rm --network smart-ats-platform_ats-network -v "$PWD/loadtest:/scripts:ro" -w /scripts \
  -e JOB_ID=<id> -e RATE=1 -e DURATION=1m grafana/k6:1.4.2 run api-load.js

# 3. Scoring throughput (after step 2, so there are applications to score)
docker compose exec -T resume-engine python - <id> 500 < loadtest/scoring_throughput.py

# 4. Take the test job off the public job board
docker exec -i ats-postgres psql -U ats_admin -d smart_ats_db < loadtest/teardown.sql
```

On Windows Git Bash, prefix the `docker` commands with `MSYS_NO_PATHCONV=1` and use `$(pwd -W)`
instead of `$PWD`. k6 exits with code 99 when a pass mark is missed, so it can gate a release.

The test candidates and applications stay in the database (only the load-test recruiter sees
them) until it is reset.
