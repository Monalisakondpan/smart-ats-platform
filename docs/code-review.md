# Code review checklist

How changes to Smart ATS are reviewed. The pull request template has the short version as tick-boxes;
this page says **why** each rule exists, **how** to check it, and the **real problem from this
project** it catches. Every example below happened while building it.

## How a review works

- **Small pull requests.** One feature or fix per pull request, so it can be read in one sitting.
  Each phase of this project was one pull request, with one commit per step.
- **The author goes first.** Before asking for review, the author fills in the template, reads
  their own diff, and runs the checks. CI must be green; a reviewer should not find a lint error.
- **Read in this order:** the description, then the tests (they say what the change promises),
  then the code, then the docs.
- **Label comments.** *Blocking:* must change before merging (a bug, a security or privacy problem,
  a missing test). *Suggestion:* better, but optional. *Nit:* style or wording. Ask questions instead
  of assuming: "What happens if RabbitMQ is down here?"
- **Approve only what you understand.** If a part is unclear, the code or a comment needs to say
  more, not the reviewer guess.

## 1. Tests

**The test must fail without the change.** A test that passes either way proves nothing.
How to check: remove the fix (or the rule) and run the test; it must go red. Then restore.

> *Caught here:* the test for "two accounts cannot share an email in a different case" passed even
> with the `lower(email)` index deleted. It inserted the lowercase form, which the plain `UNIQUE`
> rule already blocks. It now inserts the UPPERCASE form, which only the index blocks.

**Tests do not depend on each other's data.** A test that reads "the top 5 candidates of job 1"
breaks when another test adds applicants.

> *Caught here:* the assistant test broke once the integration tests for emails added more
> applicants to the same job. It now fixes its own applicant's date, so it ranks first regardless.

**Check from the caller's point of view.** Test the way the real client connects.

> *Caught here:* a check of the new database password, run *inside* the Postgres container, said
> both the new and the old password worked: connections from inside are trusted without one. Run
> from another container, as the services connect, the old one was correctly refused.

**Build from clean before saying "it works"** (`mvn clean verify`, a fresh Docker build).

> *Caught here:* a duplicated test helper broke the Docker build while the local, incremental
> build still passed, so a live test was run against an old container.

## 2. Access and security

**Every endpoint has a role rule and an ownership check.** The role rule is in `SecurityConfig`;
ownership is checked in the service. Someone else's job or application answers **404**, the same as
one that does not exist, so ids cannot be probed. Check: is there an integration test where a
second recruiter or a candidate tries it?

**Validate on the server.** Size, type and allowed values, even if the browser already checks.
Stage and job-status changes take typed bodies with fixed allowed values; uploads must be real PDFs.

**Output that another program reads is defused.** A candidate's name in a CSV can be a spreadsheet
formula (`=HYPERLINK(...)`); `CandidateCsv` writes it as text. Names and titles in emails cannot add
mail headers. Resume text shown in the dashboard is shown as text, never as HTML.

**No secrets in git, including tests, tools and docs.** Real values live in `.env`; new settings get
an empty line in `.env.example`; the service refuses to start without required ones instead of
falling back to a default.

> *Caught here:* GitGuardian flagged a demo email-and-password pair written into the accessibility
> audit tool. It now reads logins only from environment variables.

**Expensive work is bounded.** Anything a user can trigger many times needs a limit: login
attempts (rate limiter), password hashing (`BulkheadPasswordEncoder`), assistant questions, page
sizes, the size of text sent to the model.

> *Caught here:* the pattern that removes email addresses before resume text goes to the model got
> 4x slower each time the text doubled. A huge PDF could have stalled the AI worker. The text is now
> cut to size first and the pattern is bounded; a test guards it.

## 3. Privacy

**No personal data in logs, metric labels or webhooks.** Log ids and counts; never names, email
addresses or resume text. Metric labels are small fixed sets (a stage, an outcome), never a user id:
every distinct value is a new time series and a leak. Webhooks carry ids and stages only.
Check: search the diff for `log.` and `.tag(` and read what goes in.

**New personal data is documented** in `docs/privacy.md`: where it is stored, who can see it, how
long it is kept, and what leaves the system.

**Deletion still works.** A new table holding data about an application references it with
`ON DELETE CASCADE`, or "delete my account" leaves it behind (the account-deletion integration test
counts rows in every such table; add the new one there).

## 4. Data and migrations

**Two places for every schema change:** `database/init.sql` for a fresh database, and a
`migrate-*.sql` for the existing one. The migration must be **safe to run twice**
(`IF NOT EXISTS`, `ON CONFLICT DO NOTHING`). Check: run it twice against a copy.

**Queries match their indexes.** A list that is filtered and sorted needs an index on exactly those
columns, and pages with a stable order (a tie-breaker such as the id).

**Two services, one contract.** When Java and Python both declare the same RabbitMQ queue, their
settings must match exactly, or RabbitMQ refuses the second one and scoring stops.
`test_queue_contract.py` and an integration test check this; a change to one side needs the other.

## 5. Failure and operations

**Every dependency can be down.** Ask for each new call: what does the user see if the database,
RabbitMQ, the model or the mail server is down or slow? It should be a clear error or a retry later,
never a hang. Every outside call needs a timeout.

> *Caught here:* with the default `open-in-view`, each request held a database connection while it
> waited for password hashing, so a sign-up flood starved the job board. It is now off.

**Retries keep their identity.** A retried message keeps its request ID (for tracing) and its
attempt count; after the last try it is parked with the reason, not retried forever or dropped.

**Nothing alarming that is not broken.** A normal event must not look like a failure.

> *Caught here:* a resume still queued when its candidate deleted their account would have been
> parked as "failed" and raised an alert. The scorer now skips it with the outcome `deleted`.

**Metrics and alerts are tested against what they claim.** A new failure mode gets a counter; if
someone must act, an alert in `monitoring/alerts.yml` with a test in `alerts.test.yml` and a runbook
entry. Counters with labels are created at 0 at startup.

> *Caught here:* a counter created at its first use had no earlier value to compare with, so
> Prometheus missed the first event. And the password-guessing alert counted only failed logins, so
> it went quiet exactly when the rate limiter started blocking the attack; it now counts both.

**Rules hold across every channel.** A rule about what a user may see applies to every way it
reaches them.

> *Caught here:* a rejection is hidden from the portal for 48 hours. The rejection email follows the
> same delay; a unit test fails if that is removed.

## 6. API docs, accessibility, docs

- New endpoints have an `@Operation` summary; the API-docs integration test compares the docs with
  the real endpoints and fails on a missing one.
- UI changes: reachable and usable with the keyboard alone, visible focus, a label on every field,
  errors announced (`role="alert"`), and the axe tests pass. Colour contrast is checked in a real
  browser with `tools/a11y-audit`.
- README, runbook and the `docs/` pages are updated in the same pull request as the behaviour.

## 7. Claims

Statements in the pull request (numbers, "works", "fixed") are backed by output: a test, a
measurement or a live check. When a claim turns out wrong, correct it in the pull request.

> *Caught here:* during the integrations work it was claimed that candidates still being scored
> rank above the best matches. Checked against the data, failed resumes score 0 and rank last; only
> resumes in the few seconds of scoring sit at the top. The claim was corrected, and no fix was needed.
