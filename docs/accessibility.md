# Accessibility

Both websites aim for **WCAG 2.1 level AA**. This page says how that is checked, what the first
audit found, and what is known to be missing.

## How it is checked

| Check | Where | When |
|---|---|---|
| axe-core rules (WCAG 2.1 A/AA + best practices) on the rendered components | `hr-dashboard-angular/src/app/a11y.spec.ts`, `candidate-portal-react/src/App.test.jsx` | Every pull request (CI) |
| Targeted tests: one `<main>`, every form field labelled, jobs are buttons the keyboard can reach and choose | the same two files | Every pull request (CI) |
| Full audit in a real browser: axe on 7 screens (logged out and in), colour contrast, keyboard-only job selection | [tools/a11y-audit](../tools/a11y-audit/audit.mjs) | Before a release, after UI changes |

The unit tests run in jsdom, which cannot compute colours or judge a whole page, so contrast and
page-level structure are covered by the browser audit:

```sh
docker compose up -d
cd tools/a11y-audit && npm install
# the logins it uses come from the environment, never from the code:
export CANDIDATE_EMAIL=... CANDIDATE_PASSWORD=... RECRUITER_EMAIL=... RECRUITER_PASSWORD=...
npm run audit   # exits 1 on any problem
```

## First audit (Phase 6) and the fixes

The first browser audit found **12 rule breaks on 7 screens**, plus one problem axe cannot see.
After the fixes, the same audit finds **0**.

| Problem | Who it affected | Fix |
|---|---|---|
| Job lists were clickable `<div>`/`<li>`: **Tab never reached them** (portal: only "Log out" was reachable) | Keyboard and screen-reader users could not choose a job, so could not apply or review | The job title is a real `<button>` with `aria-pressed`; CSS stretches its click area over the whole card, so the mouse still works anywhere on it |
| No `<main>` landmark | Screen-reader users could not jump to the content | One `<main>` around everything under the header |
| "Send Offer" white on green: contrast 3.3:1; small skills text 4.4:1 (minimum 4.5:1) | Low vision, bright screens | Darker green `#15803d` (5:1) and grey `#475569` (7:1) |
| "Post a job" fields had placeholders only | The hint vanished while typing; screen readers announce placeholders inconsistently | Visible `<label>`s |
| Sign-up password hint was inside the label | The field was announced as "Password At least 10 characters" | Hint outside the label, linked with `aria-describedby` |
| Tab titles were the generator defaults ("candidate-portal-react", "HrDashboardAngular") | The title is the first thing a screen reader announces | "Smart ATS — Candidate Career Portal" / "Recruiter Dashboard" |
| No focus outline on some controls | Keyboard users lose track of where they are | A site-wide `:focus-visible` outline that component styles cannot remove |

Already in place before the audit: labelled login and sign-up forms, errors announced with
`role="alert"`, status messages with `role="status"`, and pager position in an `aria-live` region.

## Known gaps

- **Fixed since:** the portal announces "Application #N has been processed…" in a polite live
  region when scoring finishes, and choosing a job moves focus to the apply form. The dark theme
  (black, white, dark orange) passes the browser audit's colour-contrast rule on all 7 screens.
- **Dashboard focus after choosing a job stays on the job** (the candidate list is next to it).
- **No manual screen-reader test yet** (NVDA, VoiceOver). Automated tools catch roughly a third to
  half of real problems; a short manual pass is the next step.
