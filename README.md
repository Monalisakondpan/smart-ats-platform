# Smart ATS

An applicant tracking system: candidates apply to jobs with a PDF resume, the resume is scored
against the job's required skills, and recruiters review ranked candidates and move them through
a hiring pipeline. An AI layer reads resumes with checked evidence, searches them by meaning,
answers recruiters' questions with read-only tools, and proposes moves that only a recruiter can
approve.

Four applications (Java, Python, React, Angular) on Postgres and RabbitMQ, started with one
command, with tests and CI on every pull request, logs, metrics, dashboards, alerts and a runbook.

## Contents

- [What it does](#what-it-does)
- [Architecture](#architecture)
- [Run it](#run-it)
- [Try it](#try-it)
- [Tests and CI](#tests-and-ci)
- [Project layout](#project-layout)
- [Documentation](#documentation)
- [Design decisions](#design-decisions)

## What it does

**Candidates** (React portal, http://localhost:5173)
- Sign up, browse open jobs, apply with a PDF resume.
- See their applications and stages. A rejection is shown only after a delay (48 hours by
  default), as many companies do.
- Delete their account: the account, applications, resume files and everything made from them are
  erased in one step, after confirming the password ([docs/privacy.md](docs/privacy.md)).

**Recruiters** (Angular dashboard, http://localhost:4200)
- Post and close jobs; see each job's candidates ranked by match score, with the skills found.
- Resumes are scored against the whole job: its required skills (70%), plus the tech terms its
  description (20%) and title (10%) mention, read with aliases and negations ("no Kubernetes
  needed" asks for none). A part with no keywords drops out, so a job with only a skills list
  scores as before. Each candidate card has a "Why this score?" section: every part's weight,
  how many of its keywords were found, and each matched (✓) and missing (✗) keyword.
- When the AI analysis is on, its checked evidence then weighs the required skills: a skill
  proven by a real resume line counts fully, one whose quote was not in the resume counts half,
  and one only named ("I'd like to learn Kubernetes") counts nothing. If no person has acted on
  the application yet, the ATS revises its decision (a lifted rejection's email is cancelled);
  otherwise only the score changes. The card shows the keyword score, the new score, and the
  AI's verdict on each skill.
- The AI step is a LangGraph workflow (analyse → evidence guardrail → human review, proposal or
  nothing): evidence that is not in the resume sends the application to a recruiter, and a strong
  verified match becomes a "move to Interview" suggestion the recruiter approves or declines
  ([docs/ai.md](docs/ai.md#4b-screening-workflow-langgraph)).
- Measured: on 15 labelled resume and job cases, keywords alone decide 93% right with 1 wrongful
  auto-rejection; with the AI evidence and the LangGraph workflow, 100% with none. CI fails any pull
  request that brings a wrongful rejection back ([evals/RESULTS.md](evals/RESULTS.md#ats-decisions)).
- Set an ATS pass mark per job (default 60%). Each scored resume is decided automatically:
  at or above the mark it moves to SCREENING; up to 15 points below, it waits for a recruiter;
  lower, it is rejected (shown and emailed after the usual delay). An unreadable resume or a
  job without required skills is never rejected by the machine, and a recruiter can overrule any
  automatic rejection, which also cancels its pending email. Each card shows the ATS decision.
- Move candidates through APPLIED → SCREENING → INTERVIEW → OFFER, or REJECTED.
- Read the AI's analysis of a resume: each required skill as found (with the resume line as
  evidence), not found, or unverified.
- Search all their resumes by meaning and by words ("who has run Kubernetes in production?").
- Ask the assistant questions in plain English. It looks things up with read-only tools.
- Approve or decline the assistant's suggestions. Nothing moves until a recruiter approves.
- Export a job's candidates as CSV.

**Integrations**
- Candidates get an email for an interview, an offer, or (after the same delay) a rejection.
- A signed webhook tells other systems about every stage change.
- Both go through an outbox: saved with the change, delivered in the background, retried
  through outages ([docs/integrations.md](docs/integrations.md)).

**Security**
- Login with a JWT in an HttpOnly cookie (one cookie per kind of account, so a candidate and a recruiter can be logged in side by side in one browser), bcrypt passwords, CSRF header check.
- Forgot password: a single-use reset link that expires after 30 minutes. Only its hash is stored, the answer never reveals whether an email has an account, and a reset logs out every session.
- Strict Content-Security-Policy and other security headers on both sites, checked on every pull request by an OWASP ZAP scan of the running stack (DAST) next to CodeQL (SAST).
- Roles and ownership: a recruiter only ever sees their own jobs' candidates; a candidate only
  their own applications. "Not yours" answers the same 404 as "does not exist".
- Login rate limiting, a password-hashing bulkhead, input limits everywhere, no secrets in git.

## Architecture

```mermaid
flowchart LR
    subgraph Browser
        RP["Candidate portal<br/>React · :5173"]
        HD["Recruiter dashboard<br/>Angular · :4200"]
    end

    CS["Core service<br/>Java 21 · Spring Boot · :8080<br/>login, jobs, applications,<br/>search, assistant, approvals"]
    RE["Resume engine<br/>Python · FastAPI<br/>PDF text, scoring,<br/>AI analysis, search index"]
    PG[("Postgres 17<br/>+ pgvector")]
    MQ[["RabbitMQ<br/>scoring queue"]]
    FS[("Resume files<br/>shared volume")]
    LLM(["Language model<br/>Groq, OpenAI-compatible API"])

    RP -->|REST + cookie| CS
    HD -->|REST + cookie| CS
    CS -->|SQL| PG
    CS -->|"publish job (+ request id)"| MQ
    CS -->|writes| FS
    CS -->|question embedding| RE
    CS -->|assistant| LLM
    MQ -->|consume| RE
    RE -->|reads| FS
    RE -->|scores, analyses, passages| PG
    RE -->|resume analysis| LLM
```

**An application's journey**

1. The candidate uploads a PDF. The core service checks it, stores the file, saves the
   application and publishes a message to RabbitMQ, all with one request id for tracing.
2. The resume engine takes the message, reads the PDF text and scores it against the job's
   skills, with retries, a retry queue and a "parked" queue for resumes that keep failing.
3. In the background it asks the language model which skills the resume shows, and keeps a
   "found" only if the quoted evidence really is in the resume. It also splits the resume into
   passages with embeddings (a local model) for search.
4. The recruiter sees the ranked list, the analysis and the search results, all from the core
   service, which checks ownership on every request.

The resume engine has no port open to the outside: only other containers can reach it.

Not drawn: **Prometheus** collects metrics from the core service, the resume engine and
RabbitMQ every 15 seconds; **Grafana** shows them on a dashboard, and alert rules point to the
[runbook](docs/runbook.md).

## Run it

You need Docker (Docker Desktop on Windows or macOS).

```sh
git clone https://github.com/Monalisakondpan/smart-ats-platform.git
cd smart-ats-platform
cp .env.example .env      # then fill in the values (see below)
docker compose up -d --build
docker compose ps         # wait until every service says "healthy" (about a minute)
```

`.env` needs four random secrets: `JWT_SECRET`, `GRAFANA_ADMIN_PASSWORD`, `POSTGRES_PASSWORD` and
`RABBITMQ_PASSWORD`. `.env.example` explains each one and how to generate them. `LLM_API_KEY` is
optional: without it the AI analysis and the assistant are off, and everything else works.

| Address | What |
|---|---|
| http://localhost:5173 | Candidate portal |
| http://localhost:4200 | Recruiter dashboard |
| http://localhost:8080/api | REST API |
| http://localhost:8080/api/docs | **API documentation**: every endpoint, with a "Try it out" button |
| http://localhost:3000 | Grafana dashboard (user `admin`, password from `.env`) |
| http://localhost:8025 | Mailpit: every email the system sends lands here (nothing reaches real inboxes) |
| http://localhost:9090 | Prometheus |
| http://localhost:15672 | RabbitMQ admin |

Grafana, Prometheus, RabbitMQ and Postgres listen on this computer only.

Stop with `docker compose down`; the data stays in Docker volumes.

## Try it

A new database starts with two accounts (password `ChangeMe123!`, for local use only):

| Account | Role |
|---|---|
| `recruiter@smartats.com` | Recruiter, with one open job |
| `rahul@example.com` | Candidate |

Anyone can sign up as a candidate in the portal. Recruiter accounts are only created on the
server:

```sh
docker compose exec core-service java -jar app.jar create-recruiter "Full Name" name@company.com
```

It asks for the password (or reads `RECRUITER_PASSWORD`).

Sample resumes to upload are in [evals/resumes/](evals/resumes/); turn one into a PDF with
`python evals/make_pdf.py evals/resumes/farhan-backend.txt farhan.pdf`.

## Tests and CI

| Part | Command | What runs |
|---|---|---|
| Java | `cd core-service-java && ./mvnw verify` | Checkstyle, unit tests, integration tests against real Postgres and RabbitMQ (Testcontainers, needs Docker) |
| Python | `cd resume-engine-python && pip install -r requirements-dev.txt && ruff check . ../evals && pytest` | Lint (incl. security rules), unit tests, replay of recorded AI answers |
| Angular | `cd hr-dashboard-angular && npm ci && npm run lint && npx ng test --watch=false` | Lint, component tests, accessibility (axe) |
| React | `cd candidate-portal-react && npm ci && npm run lint && npm test` | Lint, component tests, accessibility (axe) |
| Accessibility audit | `cd tools/a11y-audit && npm install && npm run audit` | Both sites in a real browser: WCAG 2.1 AA, contrast, keyboard ([docs](docs/accessibility.md)) |
| AI evals | `python evals/run_evals.py search` and `... decision --replay evals/results/analysis-openai-gpt-oss-20b.json` | Search accuracy and ATS decision accuracy against answer keys ([evals/](evals/README.md)) |
| Alerts | see [docs/runbook.md](docs/runbook.md#maintenance-notes) | Unit tests for every alert rule |

GitHub Actions runs all of these, builds every Docker image, and checks the monitoring
configuration on each pull request ([.github/workflows/ci.yml](.github/workflows/ci.yml)).

## Project layout

```
core-service-java/       Spring Boot API: auth, jobs, applications, search, assistant, approvals
resume-engine-python/    FastAPI worker: PDF text, scoring, AI analysis, search index
candidate-portal-react/  Candidate website (Vite + React)
hr-dashboard-angular/    Recruiter website (Angular)
database/                init.sql for a new database, migrate-*.sql for existing ones
monitoring/              Prometheus config and alert rules (with tests), Grafana dashboard
evals/                   AI answer keys, sample resumes, eval runner and results
loadtest/                k6 load test and its data setup
docs/                    AI design, performance results, runbook
```

## Documentation

| Document | About |
|---|---|
| [API docs](http://localhost:8080/api/docs) (when running) | Every endpoint, its inputs and outputs, generated from the code; raw OpenAPI at `/api/openapi` |
| [docs/ai.md](docs/ai.md) | How each AI feature works, its guardrails, and what live testing changed |
| [evals/RESULTS.md](evals/RESULTS.md) | How accurate the AI is, measured, and the decisions the numbers drove |
| [docs/performance.md](docs/performance.md) | Load test results, the bottlenecks found and how they were fixed |
| [docs/privacy.md](docs/privacy.md) | What personal data is kept, who sees it, what goes to the AI provider, retention, known gaps |
| [docs/threat-model.md](docs/threat-model.md) | STRIDE threat model: trust boundaries, threats, controls and where each is tested; SAST with CodeQL |
| [docs/security-testing.md](docs/security-testing.md) | SAST (CodeQL), secret scanning and DAST (OWASP ZAP in CI): what each finds, what the scan found and how it was fixed |
| [docs/adr/](docs/adr/README.md) | Design decisions: outbox, AI suggests / people decide, hybrid search, queue retries |
| [docs/code-review.md](docs/code-review.md) | How changes are reviewed, with the real bugs each rule catches |
| [docs/integrations.md](docs/integrations.md) | CSV export, candidate emails, the signed webhook, and the outbox that delivers them |
| [docs/accessibility.md](docs/accessibility.md) | WCAG 2.1 AA: how it is checked, what the audit found and fixed, known gaps |
| [docs/runbook.md](docs/runbook.md) | What each alert means, how to check it and how to fix it; maintenance tasks |

## Design decisions

- **The AI suggests; people decide.** The assistant's tools can only read, plus one that saves a
  *proposal*. The AI may propose moving someone forward, never rejecting them or making an
  offer, which is enforced in code and by a database constraint.
- **Evidence is checked, not trusted.** A skill counts as found only if the quoted line is really
  in the resume. Otherwise it is shown as "unverified".
- **The AI is optional.** Keyword scoring, the pipeline and search by words work without any API
  key, and an AI outage never blocks hiring.
- **Resumes are processed through a queue,** so uploads stay fast and a failing resume is retried
  or set aside without blocking others.
- **Ownership is checked in the service layer on every request,** not only in the user interface.
- **Measured, not assumed:** performance changes come from load tests, and AI prompt and model
  choices from evals. Both documents record the misses too.

Built with the help of GenAI coding tools; every change was reviewed, tested and explained step
by step.
