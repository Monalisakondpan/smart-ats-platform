from datetime import timedelta

import pytest

import ats_decision as ats


@pytest.mark.parametrize(
    ("score", "pass_mark", "expected"),
    [
        (60, 60, ats.ADVANCED),  # exactly the pass mark passes
        (100, 60, ats.ADVANCED),
        (59.99, 60, ats.NEEDS_REVIEW),
        (45, 60, ats.NEEDS_REVIEW),  # the bottom of the review band still goes to a person
        (44.99, 60, ats.REJECTED),
        (0, 60, ats.REJECTED),
        (0, 0, ats.ADVANCED),  # pass mark 0: everyone moves on
        (10, 100, ats.REJECTED),
        (85, 100, ats.NEEDS_REVIEW),
    ],
)
def test_the_score_is_compared_with_the_pass_mark(score, pass_mark, expected):
    assert ats.decide(score, pass_mark, has_text=True) == expected


def test_a_job_without_a_pass_mark_uses_the_default():
    assert ats.decide(ats.DEFAULT_PASS_MARK, None, has_text=True) == ats.ADVANCED
    assert ats.decide(0, None, has_text=True) == ats.REJECTED


def test_an_unreadable_resume_is_never_rejected_by_the_machine():
    assert ats.decide(0, 60, has_text=False) == ats.NEEDS_REVIEW


def test_a_job_with_no_required_skills_is_never_auto_rejected():
    assert ats.decide(0, 60, has_text=True, has_required_skills=False) == ats.NEEDS_REVIEW


@pytest.mark.parametrize(
    ("text", "expected"),
    [
        ("48h", timedelta(hours=48)),
        ("2m", timedelta(minutes=2)),
        ("30s", timedelta(seconds=30)),
        ("2d", timedelta(days=2)),
        ("1500", timedelta(milliseconds=1500)),  # Spring reads a bare number as milliseconds
        (" 5M ", timedelta(minutes=5)),
    ],
)
def test_delays_are_read_like_spring_reads_them(text, expected):
    assert ats.parse_duration(text) == expected


@pytest.mark.parametrize("text", ["", "soon", "-2h", "2 weeks", None])
def test_an_unreadable_delay_falls_back_to_the_safe_default(text):
    assert ats.parse_duration(text) == timedelta(hours=48)


def test_after_the_ai_check_the_pass_mark_decides_unless_the_evidence_failed():
    assert ats.revise(80, 60, evidence_checked_out=True) == ats.ADVANCED
    assert ats.revise(10, 60, evidence_checked_out=True) == ats.REJECTED
    assert ats.revise(80, 60, evidence_checked_out=False) == ats.NEEDS_REVIEW
    assert ats.revise(10, 60, evidence_checked_out=False) == ats.NEEDS_REVIEW
