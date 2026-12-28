# Smart ATS

[![CI](https://github.com/Monalisakondpan/smart-ats-platform/actions/workflows/ci.yml/badge.svg)](https://github.com/Monalisakondpan/smart-ats-platform/actions/workflows/ci.yml)
[![CodeQL](https://github.com/Monalisakondpan/smart-ats-platform/actions/workflows/codeql.yml/badge.svg)](https://github.com/Monalisakondpan/smart-ats-platform/actions/workflows/codeql.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-orange.svg)](LICENSE)

An applicant tracking system that scores every resume against the job, decides who moves on by
the recruiter's pass mark, proves each skill with a real line from the resume, and never lets the
AI make a decision a person has not approved.

![Demo: a candidate applies, the ATS scores and decides, the recruiter reviews](docs/images/demo.gif)

## Highlights

- **ATS scoring and decision.** Each resume is scored against the whole job description: required
  skills 70%, description 20%, title 10%. At or above the job's pass mark it moves on by itself,
  just below waits for a recruiter, and far below is rejected. A recruiter can overrule any of it.
- **"Why this score?"** Every keyword of the job, shown as found or missing, on each candidate.
- **AI with checked evidence.** A LangGraph workflow asks a language model which skills the resume
  shows and keeps a skill only if its quoted line really is in the resume.
- **Measured.** On 15 labelled cases: keywords alone 93% right; with the AI evidence 100%, with no
  wrongful rejections. CI fails any change that brings one back.
- **Search and assistant.** Hybrid search over all resumes (meaning + words), and an assistant
  with read-only tools whose suggestions wait for a recruiter's approval.
- **Secure by design.** JWT in HttpOnly cookies, roles and ownership checks, rate limiting,
  single-use password reset links, strict CSP; CodeQL (SAST) and OWASP ZAP (DAST) on every pull request.
- **Production habits.** Message queue with retries, outbox for emails and webhooks, metrics,
  Grafana dashboard, alerts with a runbook, load tests.

Full list: [docs/features.md](docs/features.md).

## Screenshots

| Recruiter dashboard | Candidate portal |
|---|---|
| ![Ranked candidates with ATS decisions](docs/images/dashboard-candidates.png) | ![Open jobs and the apply form](docs/images/portal.png) |
| **AI assistant and suggestions** | **Grafana monitoring** |
| ![AI suggestions awaiting approval](docs/images/dashboard-assistant.png) | ![Grafana dashboard](docs/images/grafana.png) |

## Tech stack

| Part | Built with |
|---|---|
| Core API | Java 21, Spring Boot, Spring Security, JPA / JdbcClient |
| Resume engine | Python, FastAPI, LangGraph, pgvector embeddings |
| Candidate portal | React, Vite |
| Recruiter dashboard | Angular (signals) |
| Data and messaging | PostgreSQL 17 + pgvector, RabbitMQ |
| Operations | Docker Compose, nginx, Prometheus, Grafana, Mailpit |
| Quality | GitHub Actions, Testcontainers, CodeQL, OWASP ZAP, axe accessibility tests, k6 |

## Architecture

```mermaid
flowchart LR
    RP["Candidate portal<br/>React"] -->|REST + cookie| CS
    HD["Recruiter dashboard<br/>Angular"] -->|REST + cookie| CS
    CS["Core service<br/>Java · Spring Boot"] -->|SQL| PG[("Postgres<br/>+ pgvector")]
    CS -->|publish| MQ[["RabbitMQ"]]
    MQ -->|consume| RE["Resume engine<br/>Python · LangGraph"]
    RE -->|scores, evidence, passages| PG
    RE -->|analysis| LLM(["Language model"])
    CS -->|assistant| LLM
```

How an application flows through it: [docs/features.md](docs/features.md#an-applications-journey).

## Quick start

You need Docker.

```sh
git clone https://github.com/Monalisakondpan/smart-ats-platform.git
cd smart-ats-platform
cp .env.example .env      # fill in the secrets; the file explains each one
docker compose up -d --build
```

`LLM_API_KEY` in `.env` is optional: without it the AI features are off and everything else works.

| Address | What |
|---|---|
| http://localhost:5173 | Candidate portal |
| http://localhost:4200 | Recruiter dashboard |
| http://localhost:8080/api/docs | API documentation (try every endpoint) |
| http://localhost:3000 | Grafana (user `admin`, password from `.env`) |
| http://localhost:8025 | Mailpit: every email the system sends |

A new database has two local accounts, password `ChangeMe123!`: recruiter
`recruiter@smartats.com` and candidate `rahul@example.com`. Sample resumes are in
[evals/resumes/](evals/resumes/). More recruiters:

```sh
docker compose exec core-service java -jar app.jar create-recruiter "Full Name" name@company.com
```

## Tests

| Part | Command |
|---|---|
| Java | `cd core-service-java && ./mvnw verify` |
| Python | `cd resume-engine-python && pytest` |
| React | `cd candidate-portal-react && npm test` |
| Angular | `cd hr-dashboard-angular && npx ng test --watch=false` |
| AI evals | `python evals/run_evals.py decision --replay evals/results/analysis-openai-gpt-oss-20b.json` |

GitHub Actions runs all of them on every pull request, along with lint, the Docker builds,
monitoring checks, CodeQL and an OWASP ZAP scan ([ci.yml](.github/workflows/ci.yml)).

## Documentation

| Document | About |
|---|---|
| [features.md](docs/features.md) | Everything the system does, the application's journey, design decisions |
| [ai.md](docs/ai.md) | How each AI feature works and its guardrails |
| [evals/RESULTS.md](evals/RESULTS.md) | How accurate the AI is, measured |
| [threat-model.md](docs/threat-model.md) | STRIDE threat model |
| [security-testing.md](docs/security-testing.md) | SAST, secret scanning and DAST results |
| [performance.md](docs/performance.md) | Load tests and the bottlenecks fixed |
| [privacy.md](docs/privacy.md) | Personal data kept, who sees it, retention |
| [integrations.md](docs/integrations.md) | CSV export, emails, signed webhook, outbox |
| [accessibility.md](docs/accessibility.md) | WCAG 2.1 AA checks |
| [runbook.md](docs/runbook.md) | What each alert means and how to fix it |
| [adr/](docs/adr/README.md) | Architecture decision records |

## Roadmap

What comes next, most of it already listed as a known gap in the docs:

**Deployment and scale**
- Deploy to the cloud behind HTTPS (cookies then `Secure`), with Kubernetes manifests or Helm.
- Move the login and assistant rate limits to Redis, so several API instances share them.
- Encrypted storage and backups for the database and resume files.

**Security**
- Logged-in, active OWASP ZAP scan (today it is the passive baseline).
- Email verification on sign-up and two-factor login for recruiters.

**Product**
- Candidate consent before the resume goes to the AI provider, and a retention rule
  (delete applications 12 months after the job closes).
- Interview scheduling, and teams of recruiters sharing a company's jobs.
- OCR, so scanned (image-only) PDF resumes can be read too.

**AI**
- An MCP server, so AI tools such as Claude Desktop can use the read-only recruiter tools.
- More borderline eval cases (longer resumes, resumes in other formats) before trusting new models.

**Quality**
- End-to-end browser tests (Playwright) in CI, and a manual screen-reader pass (NVDA).
- Tracing across Java and Python with OpenTelemetry.

## License

[MIT](LICENSE) © 2026 Monalisa Kondpan. You may use, copy and change this code, but every copy
must keep the copyright notice and the license.

Built with the help of GenAI coding tools; every change was reviewed, tested and explained step
by step.
