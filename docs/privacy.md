# Privacy: what personal data Smart ATS keeps, shares, and for how long

An applicant tracking system is mostly personal data: names, email addresses, work histories.
This page lists every place it lives, who can see it, what leaves the system, and what is not done
yet. Each statement was checked against the code and the running system (see "How this was checked").

This is an engineering description, not legal advice. A real deployment would need a privacy notice,
a lawful basis for processing (e.g. GDPR/DPDP consent or legitimate interest), and data processing
agreements with the providers below.

## What is stored, and where

| Data | Where | Who can see it | Kept for |
|---|---|---|---|
| Name, email, role | `users` | The person; a recruiter sees a candidate's name and email only for applications to **their own** jobs | Until the candidate deletes their account (see below) |
| Password | `users.password_hash` | Nobody: a bcrypt hash, never the password | As above |
| Resume PDF | Docker volume `resume_uploads`, under a random file name | The candidate, and the recruiter of that job | As long as the application |
| Skills found, score, stage | `applications` | Recruiter: all; candidate: their stage (a rejection only after the notice delay) | As long as the application |
| Resume passages and their embeddings | `resume_chunks` | The job's recruiter, through search | Deleted with the application |
| AI analysis: summary and quotes from the resume | `ai_analyses` | The job's recruiter only, never the candidate | Deleted with the application |
| AI suggestions and their reasons | `ai_suggestions` | The job's recruiter | Deleted with the application |
| Queued emails (name, email, job title) | `outbox_events` | Operators (database access) | **30 days** after sending or failing, then deleted nightly (`NOTIFY_RETENTION`) |
| Password reset links (a SHA-256 hash of the secret, never the secret) | `password_reset_tokens` | Operators (database access) | The link works once, for 30 minutes; rows are deleted after **1 day**, or with the account |
| Message to the scorer | RabbitMQ | Internal | Until processed. Ids and a random file name only |
| Login cookie (`ats_candidate` or `ats_recruiter`, one per kind of account) | The browser | HttpOnly: page scripts cannot read it. It holds the user id and times, no name or email | 60 minutes |
| Logs | Container output | Operators | Ids, stages and timings only: **no names or email addresses** |
| Metrics | Prometheus | Operators | 7 days. Labels are fixed sets (stage, outcome); no user data |
| Sent emails (test setup) | Mailpit | Anyone on this computer | Newest 5,000; cleared when Mailpit restarts |

## What leaves the system

| Recipient | What is sent | What is not sent | Why |
|---|---|---|---|
| **LLM provider** (Groq, set by `LLM_BASE_URL`): resume analysis | The job's title, description and skills; the resume text with email addresses, phone numbers and links replaced by `[email]`, `[phone]`, `[link]` | Contact details | To judge skills against the job. **The candidate's name and work history are still in the text**: this is minimisation, not anonymisation |
| **LLM provider**: assistant | The recruiter's question and tool results: candidate names, scores, stages, skills, resume passages | Email addresses of anyone (a test fails if one is sent) | To answer the question |
| **Webhook receiver** (`WEBHOOK_URL`) | Application id, job id and title, stages, time | Names and email addresses | Another system gets the least it needs |
| **Candidate's inbox** (via SMTP) | Their own name, the job title, the stage | Anything about other people | To tell them |
| Embedding model | Nothing leaves: it runs inside the `resume-engine` container | | Search by meaning |

With no `LLM_API_KEY`, nothing is sent to any LLM provider; scoring, pipeline and word search still work.

## Principles applied

- **Data minimisation:** contact details are stripped before AI analysis; webhooks carry ids; the
  login token holds only an id; logs hold ids.
- **Least privilege:** a recruiter sees only their own jobs' candidates; "not yours" answers the same
  404 as "does not exist"; candidates never see AI analyses or other people.
- **Storage limitation:** finished notifications are deleted after 30 days; AI data and search
  passages go with their application.
- **Right to erasure:** a candidate can delete their account and everything made from it.
- **Security:** bcrypt passwords, HttpOnly + SameSite cookies, CSRF header, rate-limited login,
  secrets only in `.env`, databases and queues reachable only from this computer.

## Deleting my data (right to erasure)

A candidate can erase their account from the portal ("Delete my account", then their password again).
`POST /api/auth/delete-account` then:

1. re-checks the password with the login check itself, so the same rate limit (429 after 5 wrong
   passwords) applies, and a laptop someone left logged in is not enough;
2. in **one transaction**, deletes their applications and their user row. Every table made from an
   application (`ai_analyses`, `resume_chunks`, `search_index_queue`, `ai_suggestions`,
   `outbox_events`) is `ON DELETE CASCADE`, so the database removes those rows itself;
3. after the commit, deletes their resume files (only inside the uploads folder);
4. clears the login cookie. An old copy of the cookie is useless: the user no longer exists;
5. logs one line with the user id and counts only, and counts `ats_accounts_deleted_total`.

A resume still waiting in RabbitMQ when this happens is **skipped quietly** by the scorer (outcome
`deleted`), instead of being parked as a failure and raising an alert.

Recruiter accounts cannot be deleted this way (403): their jobs hold other people's applications, so
that is an administrator's job. **Not covered:** emails already delivered to the candidate's inbox,
and data the LLM provider may keep under its own terms (gap 4).

## Known gaps

1. **No retention for applications.** Applications and resumes are kept indefinitely, even for
   closed jobs. Needed: a policy such as "delete 12 months after the job closes", run nightly like
   the outbox clean-up.
2. **No consent step.** The application form does not tell the candidate that their resume is
   analysed by an outside AI provider, or ask them to agree.
3. **Encryption.** Locally the API runs over plain HTTP and the database volume is not encrypted.
   Production needs TLS everywhere and encrypted storage and backups (there are no backups yet).
4. **The LLM provider's own retention** is governed by its terms; check them, and prefer a
   zero-retention option, before real data is sent.

## How this was checked

- Every container's logs scanned for email-like strings, after a session that signed up, failed a
  login, uploaded a resume, was scored and was emailed: **0 found**.
- The JWT claims, the queue message and the webhook payload read in the code; the webhook payload
  also captured live.
- Tests: no email address in any request to the model (`ApplicationFlowIT`); contact details
  redacted (`resume-engine-python` tests); webhook without name or email (`NotificationsTest`); the
  nightly clean-up deletes only finished rows older than 30 days, against real Postgres.
- Account deletion (`ApplicationFlowIT`): after it, no row for the application is left in any of the
  six tables, the resume file is gone, the old cookie gets 401, the login fails, and another
  candidate's application and file are untouched. Checked that the test fails if the files are kept.
