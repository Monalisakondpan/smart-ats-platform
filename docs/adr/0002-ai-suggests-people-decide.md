# 0002. The AI suggests; a person approves every change

- Status: Accepted
- Built in: pull request #5 (Phase 5, AI)

## Context

The recruiter's assistant answers questions by calling tools (list jobs, ranked candidates, AI
analyses, resume search). It would be convenient if it could also act: "move the strong candidates
to interview". But the model can be wrong, can be misled by text inside a resume (prompt injection),
and in testing it even tried an application id it made up. Moving a candidate affects a real person,
and hiring decisions need a responsible human and a record.

## Options considered

1. **Let the AI change stages directly.** Fastest for the recruiter. But one wrong or manipulated
   answer changes a person's application with nobody checking, and responsibility is unclear.
2. **Advice in text only.** Safe, but the recruiter must re-type every suggestion, and there is no
   record of what the AI proposed or how often it was right.
3. **Structured proposal + human approval (chosen).** The AI can only create a *suggestion*; the
   recruiter approves or declines it in the dashboard.

## Decision

The assistant's tools are read-only, except one that **proposes** a stage change. A proposal is
stored in `ai_suggestions` with the move, a required reason and the model's name. Only the job's
recruiter can approve it, and approval runs the same `updateStage` and pipeline rules as a manual
move, in one transaction with the decision. Further limits:

- The AI may propose only **SCREENING or INTERVIEW**, never a rejection or an offer. This is
  enforced in Java, in the tool's schema, and by a database `CHECK` constraint.
- One open suggestion per candidate; a decision is made once (a second click gets 409).
- If the candidate was moved by hand meanwhile, approving does nothing (OUTDATED).
- Every tool checks ownership itself; the model's ids are never trusted.

## Consequences

- People stay responsible for every decision about a person, with a record of who decided what.
- The approval rate (`ats_ai_suggestions_total{event}`) measures how useful the AI really is.
- A prompt injection can at most create a suggestion a person will see, never a change.
- Slower than full automation: each move needs a click. This is intended.
- Suggestion rows are kept as a record, and deleted only with the candidate's account.

## How we know it works

- Unit tests for every rule; removing the "no rejections or offers" check made a test fail.
- Integration tests: the database constraint, double approval (one 409), OUTDATED, 404 for another
  recruiter.
- Live: asked to reject a candidate, the assistant refused; asked to move one to interview, it saved
  a suggestion and the candidate stayed put until approval.
