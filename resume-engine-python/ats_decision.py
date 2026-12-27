"""The ATS decision: what happens to an application once its resume has been scored.

Each job has a pass mark (0-100, set by the recruiter when posting it). The resume's match
score against the job is compared with it:

    score >= pass mark                        -> ADVANCED      (APPLIED -> SCREENING)
    within REVIEW_BAND points below the mark  -> NEEDS_REVIEW  (stays APPLIED, a recruiter decides)
    lower than that                           -> REJECTED      (APPLIED -> REJECTED)

A borderline score is never rejected by the machine, and neither is a resume we could not read
(a scanned PDF scores 0 only because we see no text) or a job with no required skills to compare.
A recruiter can always override an automatic rejection.
"""

import re
from datetime import timedelta

ADVANCED = "ADVANCED"
NEEDS_REVIEW = "NEEDS_REVIEW"
REJECTED = "REJECTED"

# Scores this many points (or fewer) below the pass mark go to a person, not the reject pile.
REVIEW_BAND = 15
DEFAULT_PASS_MARK = 60

# The stage each decision moves an APPLIED application to (NEEDS_REVIEW leaves it where it is).
NEXT_STAGE = {ADVANCED: "SCREENING", NEEDS_REVIEW: "APPLIED", REJECTED: "REJECTED"}


def decide(score: float, pass_mark: int | None, has_text: bool, has_required_skills: bool = True) -> str:
    if not has_text or not has_required_skills:
        return NEEDS_REVIEW  # nothing fair to compare: a person looks at it
    mark = DEFAULT_PASS_MARK if pass_mark is None else pass_mark
    if score >= mark:
        return ADVANCED
    if score >= mark - REVIEW_BAND:
        return NEEDS_REVIEW
    return REJECTED


def revise(score: float, pass_mark: int | None, evidence_checked_out: bool) -> str:
    """The decision once the AI has checked the evidence (the resume is readable by then).

    Evidence that did not check out (a quote the resume does not contain) means a person decides.
    """
    if not evidence_checked_out:
        return NEEDS_REVIEW
    return decide(score, pass_mark, has_text=True)


_DURATION = re.compile(r"^\s*(\d+)\s*(ms|s|m|h|d)?\s*$", re.IGNORECASE)
_UNIT = {"ms": "milliseconds", "s": "seconds", "m": "minutes", "h": "hours", "d": "days"}


def parse_duration(text: str, default: timedelta = timedelta(hours=48)) -> timedelta:
    """Read a delay written the way Spring reads REJECTION_NOTICE_DELAY: 48h, 2m, 30s, 2d.

    A bare number means milliseconds, as in Spring. Anything unreadable gives the default,
    so a typo makes rejections slower to show, never faster.
    """
    match = _DURATION.match(text or "")
    if not match:
        return default
    amount, unit = int(match.group(1)), (match.group(2) or "ms").lower()
    return timedelta(**{_UNIT[unit]: amount})
