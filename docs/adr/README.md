# Architecture decision records

Short records of the decisions that shape Smart ATS: the problem, the options that were considered,
what was chosen, and what it costs. A new record is added when a decision is hard to reverse or
would surprise a newcomer; an old one is never rewritten, only marked *Superseded by* a newer one.

| # | Decision | Status |
|---|---|---|
| [0001](0001-transactional-outbox.md) | Emails and webhooks go through a transactional outbox | Accepted |
| [0002](0002-ai-suggests-people-decide.md) | The AI suggests; a person approves every change | Accepted |
| [0003](0003-hybrid-resume-search.md) | Resume search combines meaning and words, inside Postgres | Accepted |
| [0004](0004-queue-retries-and-parking.md) | Failed resumes wait in a retry queue, then are parked | Accepted |

## Template

```markdown
# NNNN. Title in the form of the decision

- Status: Proposed | Accepted | Superseded by NNNN
- Built in: pull request #N

## Context
The problem and the forces at play (requirements, limits, what goes wrong today).

## Options considered
Each option with its main advantage and its main problem.

## Decision
What was chosen, in one paragraph.

## Consequences
What gets better, what it costs, and what we must now take care of.

## How we know it works
Tests, measurements or drills that back the decision.
```
