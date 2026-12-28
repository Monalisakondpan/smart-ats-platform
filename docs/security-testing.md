# Security testing

Three automated checks look at security from different sides. All run on every pull request.

| Check | Looks at | Finds | Where |
|---|---|---|---|
| **SAST**: CodeQL | the source code | dangerous patterns, such as user input reaching a log line or a query | `.github/workflows/codeql.yml`, Security → Code scanning |
| **Secret scanning**: GitHub + GitGuardian | every commit | keys and passwords written into the code | push protection, pull request check |
| **DAST**: OWASP ZAP | the **running** sites, as an attacker sees them | missing security headers, unsafe cookies, information leaks | CI job "Security scan of the running sites" |

SAST cannot see how the servers really answer; DAST cannot see the code. Together they cover both.

## The ZAP baseline scan

CI starts the API and both websites with Docker Compose, then runs the
[ZAP baseline scan](https://www.zaproxy.org/docs/docker/baseline-scan/) against the career portal,
the recruiter dashboard and the API. The baseline scan crawls each site and checks every answer
passively: it sends no attacks that change data, so it is safe on any environment.

**Any warning fails the job.** Rules that are only informational are listed, each with its reason, in
[.zap/rules.tsv](../.zap/rules.tsv). The HTML reports are kept as the `zap-reports` artifact of each run.

### What the first scan found, and the fixes

The first scan found no high-risk problems but 5 warnings. All are fixed; the scan now reports
**0 warnings** on all three targets (66 to 67 checks passed each).

| Finding | Fix |
|---|---|
| No Content-Security-Policy on either site | A strict policy (`security-headers.conf` in each site): scripts only from our own files, no inline scripts, calls only to the site itself and the API, no framing, no plugins |
| The dashboard's critical-CSS step added an inline `<script>` | Turned off (`inlineCritical: false` in angular.json), so the policy can forbid inline scripts |
| The dashboard needed `style-src 'unsafe-inline'` (Angular adds component styles as `<style>` tags) | A **nonce**: nginx writes a new random value (`$request_id`) into the page and the header on every load; Angular puts it on its `<style>` tags (`ngCspNonce`). Styles injected by anyone else are refused |
| No Permissions-Policy | Camera, microphone, location, payment and USB switched off |
| No cross-origin isolation headers | `Cross-Origin-Opener-Policy`, `-Embedder-Policy` and `-Resource-Policy` on both sites; `Cross-Origin-Resource-Policy: same-origin` on the API (Spring Security) |

Already in place before the scan: `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`,
`Referrer-Policy`, no nginx version in answers, and Spring Security's no-cache headers on the API.

Every page and feature was checked in a real browser after the change (log in, apply with a PDF,
"Why this score?", AI analysis, open resume, CSV export, forgot password) with no policy violations.

### Run it locally

With the stack running (`docker compose up -d`):

```sh
mkdir -p zap && cp .zap/rules.tsv zap/
docker run --rm --add-host=host.docker.internal:host-gateway -v "$PWD/zap:/zap/wrk:rw" \
  ghcr.io/zaproxy/zaproxy:2.17.1 zap-baseline.py -t http://host.docker.internal:5173 -c rules.tsv -r portal.html
```

Use `:4200` for the dashboard and `:8080/api/jobs` for the API. The report is `zap/portal.html`.

## Not covered yet

- **Active scanning** (ZAP sending real attack payloads such as SQL injection) and **logged-in
  scanning**. Both need a disposable environment and scripted login; the integration tests cover
  access control and injection in the meantime.
- **Dependency scanning** of known-vulnerable libraries (for example Dependabot alerts).
