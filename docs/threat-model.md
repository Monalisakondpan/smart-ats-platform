# Threat model (STRIDE)

Scope: the four services, Postgres, RabbitMQ and the LLM provider, as run by `docker-compose.yml`.
Each row names a threat, the control that answers it, and where the control is tested or written down.

## Trust boundaries

1. **Browser → Java API.** Everything from the browser is untrusted: bodies, headers, cookies, uploaded PDFs.
2. **Java API → RabbitMQ → Python worker.** Internal, but messages carry only IDs and a random file name.
3. **Python worker / Java assistant → LLM provider (Groq).** Outbound. Resume text leaves the system here.
4. **Resume text → LLM prompt.** A resume is attacker-controlled text inside a prompt (prompt injection).
5. **Java → webhook receiver / mail server.** Outbound to systems we do not control.

## STRIDE

| | Threat | Control | Evidence |
|---|---|---|---|
| **S**poofing | Password guessing | bcrypt; 429 after 5 failures per account+address or 20 per address in 15 min | `LoginRateLimiter` tests, alert `PossiblePasswordGuessing` |
| | Stolen session token via script | JWT in an HttpOnly, SameSite cookie, never readable by JavaScript | `AuthController`, API docs |
| | One login taking over another in a shared browser | Separate `ats_candidate` and `ats_recruiter` cookies; each site names itself (`X-ATS-App`), logs in only its own kind of account, and a token is accepted only from its role's cookie | `ApplicationFlowIT` separate-login tests |
| | Old sessions living on after a password reset | Each login token carries the user's session version; a reset raises it, so every older token is refused | `ApplicationFlowIT`, `JwtServiceTest` |
| | Filling someone's inbox with reset emails | At most 3 reset links per account per 15 minutes | `ApplicationFlowIT` |
| | Anyone registering as a recruiter | Sign-up creates candidates only; recruiters are created by an operator command | `AuthService`, README |
| **T**ampering | Cross-site scripting (XSS) | React and Angular escape all text; a strict Content-Security-Policy (scripts only from our own files, no inline scripts, dashboard styles only with a per-page nonce) | ZAP scan in CI, docs/security-testing.md |
| | Cross-site request forgery | Every POST/PATCH/DELETE needs the `X-Requested-With` header, which other sites cannot send | `SecurityConfig`, API docs test |
| | Invalid stage moves | Server-side stage rules; the UI is never trusted | `ApplicationService` tests |
| | Forged webhooks | HMAC-SHA256 signature over the body; weak secrets refused at startup | `NotificationsTest`, docs/integrations.md |
| | Spreadsheet formula injection in CSV export | Cells starting with `= + - @` are neutralised | CSV export tests |
| **R**epudiation | "I never moved that candidate" | Each stage change stores the previous stage and time; AI suggestion decisions store who and when; logs carry request IDs | `ai_suggestions`, structured logs |
| **I**nformation disclosure | Finding out who has an account via "forgot password" | Same 202 answer for every email; the email is sent in the background so the reply time does not differ | `ApplicationFlowIT` forgot-password tests |
| | Reset link leaked from logs or the database | Secret only in the link's #fragment (never sent to servers); only its SHA-256 hash stored; works once, for 30 minutes, newest link only | `ApplicationFlowIT` forgot-password tests |
| | Reading another recruiter's data (IDOR) | Ownership check on every job/application endpoint; not yours = 404 | integration tests per endpoint |
| | Candidates seeing scores or AI views | Candidate role gets 403 on recruiter-only endpoints | `SecurityConfig` tests |
| | Personal data in logs or to the LLM | Emails, phones and links redacted before the LLM; no emails in logs; webhooks carry IDs only | redaction tests, log scan in docs/privacy.md |
| | Secrets in the repository | `.env` ignored; secret scanning + push protection; gitleaks over full history: clean | GitHub settings, GitGuardian checks |
| | Infrastructure exposed | Postgres, RabbitMQ and admin ports bound to localhost only | `docker-compose.yml` |
| **D**enial of service | Sign-up floods exhausting CPU (bcrypt) | Bulkhead: limited concurrent hashes, extra requests get 503 + Retry-After | load test, docs/performance.md |
| | Huge pages / huge text | Pagination with a maximum page size; resume text cut and regexes bounded before redaction | `Paging`, redaction timing test |
| | Poison messages looping forever | Quorum queue delivery limit, retry queue, parked queue | queue tests, ADR 0004 |
| | Runaway AI agent | Max 6 model turns and 12 tool calls per question; 10 questions per recruiter per 5 min | assistant tests |
| **E**levation of privilege | Prompt injection making the AI act | AI tools are read-only; the AI can only propose, a recruiter approves; injection resume in the eval set | ADR 0002, evals/RESULTS.md |
| | AI claiming skills it cannot prove | Every quote is verified against the resume; unverified claims go to human review in the LangGraph workflow | `ai_analysis.verify`, `test_screening_graph.py` |

## Security in the pipeline

- **SAST:** CodeQL (`security-extended` queries) scans Java, Python and TypeScript/JavaScript on every
  pull request and weekly (`.github/workflows/codeql.yml`). Findings appear under Security → Code scanning.
- **DAST:** an OWASP ZAP baseline scan of the running portal, dashboard and API on every pull request;
  any warning fails it. Findings and fixes: [security-testing.md](security-testing.md).
- **Secrets:** GitHub secret scanning with push protection, and GitGuardian on every pull request.
- **Review:** the pull request template and [code-review.md](code-review.md) carry the security checks.

## Known gaps

- **No active or logged-in DAST.** The ZAP scan is the passive baseline (see security-testing.md).
- **No HTTPS locally.** Production needs TLS in front of both sites and the API (cookies would then be `Secure`).
- **Rate limits are in memory:** they reset on restart and are per instance. Several instances would need a shared store (Redis).
- **No encryption at rest** for the database or resume files (see docs/privacy.md).
