## What and why

<!-- What changes, and the problem it solves. Link an issue or design record if there is one. -->

## How it was tested

<!-- Commands run, new tests, and anything checked by hand (live drill, browser, screenshots). -->

- [ ] New or changed behaviour has a test, and I checked the test **fails** without the change
- [ ] CI is green (lint, unit, integration, Docker, monitoring, evals)

## Review checklist

Tick what applies; write "n/a" next to what does not. Details: [docs/code-review.md](../docs/code-review.md).

**Access and security**
- [ ] Every new endpoint has a role rule in `SecurityConfig` and checks ownership (not yours = 404)
- [ ] Input is validated on the server (size, type, allowed values), not only in the browser
- [ ] No secret, key or real password in the code, tests or docs; new settings go in `.env.example`

**Privacy**
- [ ] No names, email addresses or resume text in logs, metrics labels or webhook payloads
- [ ] New personal data is listed in `docs/privacy.md` (where, who sees it, how long it is kept)

**Data**
- [ ] Schema changes are in `database/init.sql` **and** a `migrate-*.sql` that is safe to run twice
- [ ] New tables that belong to an application use `ON DELETE CASCADE` (account deletion relies on it)

**Failure and operations**
- [ ] If a dependency is down (database, RabbitMQ, LLM, mail), the user gets a clear answer, not a hang
- [ ] New failure modes have a metric, and an alert + runbook entry if someone must act

**Docs and accessibility**
- [ ] New API endpoints have an `@Operation` summary (the API-docs test enforces it)
- [ ] UI changes work with the keyboard alone and pass the axe tests
- [ ] README / docs updated where behaviour changed

## Risk and rollback

<!-- What could go wrong in production, and how to undo it (revert, feature flag, migration back). -->
