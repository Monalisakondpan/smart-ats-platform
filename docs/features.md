# Features in detail

The [README](../README.md) gives the short version. This page lists everything the system does.

## Candidates (React portal, http://localhost:5173)

- Sign up, browse open jobs, apply with a PDF resume.
- See their applications and stages. A rejection is shown only after a delay (48 hours by
  default), as many companies do.
- Forgot password: a reset link by email that works once, for 30 minutes.
- Delete their account: the account, applications, resume files and everything made from them are
  erased in one step, after confirming the password ([privacy.md](privacy.md)).

## Recruiters (Angular dashboard, http://localhost:4200)

- Post and close jobs; see each job's candidates ranked by match score, with the skills found.
- **Whole-job scoring.** Resumes are scored against the whole job: its required skills (70%),
  plus the tech terms its description (20%) and title (10%) mention, read with aliases and
  negations ("no Kubernetes needed" asks for none). A part with no keywords drops out, so a job
  with only a skills list is scored on that list alone.
- **"Why this score?"** Each candidate card shows every part's weight, how many of its keywords
  were found, and each matched (✓) and missing (✗) keyword.
- **ATS pass mark** per job (default 60%). Each scored resume is decided automatically: at or
  above the mark it moves to SCREENING; up to 15 points below, it waits for a recruiter; lower,
  it is rejected (shown and emailed after the usual delay). An unreadable resume or a job without
  required skills is never rejected by the machine, and a recruiter can overrule any automatic
  rejection, which also cancels its pending email.
- **AI evidence.** When the AI analysis is on, its checked evidence weighs the required skills: a
  skill proven by a real resume line counts fully, one whose quote was not in the resume counts
  half, and one only named ("I'd like to learn Kubernetes") counts nothing. If no person has acted
  on the application yet, the ATS revises its decision (a lifted rejection's email is cancelled);
  otherwise only the score changes.
- **LangGraph screening workflow** (analyse → evidence guardrail → human review, proposal or
  nothing): evidence that is not in the resume sends the application to a recruiter, and a strong
  verified match becomes a "move to Interview" suggestion the recruiter approves or declines
  ([ai.md](ai.md#4b-screening-workflow-langgraph)).
- **Measured.** On 15 labelled resume and job cases, keywords alone decide 93% right with 1
  wrongful auto-rejection; with the AI evidence and the workflow, 100% with none. CI fails any
  pull request that brings a wrongful rejection back ([evals/RESULTS.md](../evals/RESULTS.md#ats-decisions)).
- Move candidates through APPLIED → SCREENING → INTERVIEW → OFFER, or REJECTED.
- Search all their resumes by meaning and by words ("who has run Kubernetes in production?").
- Ask the assistant questions in plain English. It looks things up with read-only tools.
- Approve or decline AI suggestions. Nothing moves until a recruiter approves.
- Export a job's candidates as CSV.

## Integrations

- Candidates get an email for an interview, an offer, or (after the same delay) a rejection.
- A signed webhook tells other systems about every stage change.
- Both go through an outbox: saved with the change, delivered in the background, retried
  through outages ([integrations.md](integrations.md)).

## Security

- Login with a JWT in an HttpOnly cookie, one cookie per kind of account, so a candidate and a
  recruiter can be logged in side by side in one browser. bcrypt passwords, CSRF header check.
- Forgot password: only the link's hash is stored, the answer never reveals whether an email has
  an account, and a reset logs out every session.
- Roles and ownership: a recruiter only ever sees their own jobs' candidates; a candidate only
  their own applications. "Not yours" answers the same 404 as "does not exist".
- Login rate limiting, a password-hashing bulkhead, input limits everywhere, no secrets in git.
- Strict Content-Security-Policy and other security headers on both sites, checked on every pull
  request by an OWASP ZAP scan of the running stack (DAST), next to CodeQL (SAST)
  ([security-testing.md](security-testing.md), [threat-model.md](threat-model.md)).

## An application's journey

1. The candidate uploads a PDF. The core service checks it, stores the file, saves the
   application and publishes a message to RabbitMQ, all with one request id for tracing.
2. The resume engine takes the message, reads the PDF text and scores it against the job, with
   retries, a retry queue and a "parked" queue for resumes that keep failing.
3. In the background it asks the language model which skills the resume shows, and keeps a
   "found" only if the quoted evidence really is in the resume. It also splits the resume into
   passages with embeddings (a local model) for search.
4. The recruiter sees the ranked list, the analysis and the search results, all from the core
   service, which checks ownership on every request.

The resume engine has no port open to the outside: only other containers can reach it.
Prometheus collects metrics from the core service, the resume engine and RabbitMQ every 15
seconds; Grafana shows them on a dashboard, and alert rules point to the [runbook](runbook.md).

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

More in [adr/](adr/README.md).
