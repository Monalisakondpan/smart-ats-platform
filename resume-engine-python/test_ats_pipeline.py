"""The ATS decision inside the real scoring step, against a fake database."""

import json
from contextlib import contextmanager

import pytest

import ats_decision as ats
import main

SKILLS = ["Java", "Docker", "Kubernetes", "PostgreSQL"]


class FakeCursor:
    def __init__(self, db):
        self.db = db
        self.last = None

    def execute(self, sql, params=()):
        sql = " ".join(sql.split())
        self.db["sql"].append((sql, params))
        self.last = sql

    def fetchone(self):
        if self.last.startswith("SELECT required_skills"):
            return (self.db["skills"], self.db["pass_mark"], self.db["title"], self.db["description"])
        if "RETURNING old.stage" in self.last:
            return None if self.db["stage"] is None else (self.db["stage"],)
        return None


@pytest.fixture
def db(monkeypatch):
    db = {"sql": [], "skills": SKILLS, "pass_mark": 60, "stage": "APPLIED", "text": "",
          "title": "Platform Engineer", "description": "Open position"}

    @contextmanager
    def fake_cursor():
        yield FakeCursor(db)

    monkeypatch.setattr(main, "db_cursor", fake_cursor)
    monkeypatch.setattr(main, "resume_path", lambda name: name)
    monkeypatch.setattr(main, "extract_text_from_pdf", lambda path: db["text"])
    monkeypatch.setattr(main, "AI_ENABLED", False)
    monkeypatch.setattr(main, "SEARCH_INDEX_ENABLED", False)
    monkeypatch.setattr(main, "REJECTION_EMAIL_ENABLED", True)
    return db


def run(db, text):
    db["text"] = text
    main.process_resume_event({"applicationId": 9, "jobId": 3, "resumeFileName": "r.pdf"})
    update = next(params for sql, params in db["sql"] if "RETURNING old.stage" in sql)
    emails = [params for sql, params in db["sql"] if sql.startswith("INSERT INTO outbox_events")]
    return update, emails


def test_a_strong_resume_is_advanced_to_screening(db):
    update, emails = run(db, "Java, Docker, Kubernetes and PostgreSQL in production.")
    assert update[5] == ats.ADVANCED  # ats_decision
    assert update[8] == "SCREENING"  # new stage
    assert emails == []


def test_a_weak_resume_is_rejected_and_its_email_held_back(db, monkeypatch):
    monkeypatch.setattr(main, "REJECTION_NOTICE_DELAY", ats.parse_duration("2m"))
    update, emails = run(db, "I bake bread and paint.")
    assert update[5] == ats.REJECTED
    assert update[8] == "REJECTED"
    assert emails == [(120.0, 9)]  # delivered after the notice delay, for this application


def test_a_borderline_resume_waits_for_a_recruiter(db):
    db["pass_mark"] = 80
    update, emails = run(db, "Java, Docker and Kubernetes.")  # 3 of 4 = 75%, inside the review band
    assert update[5] == ats.NEEDS_REVIEW
    assert update[8] == "APPLIED"
    assert emails == []


def test_an_application_a_recruiter_already_moved_gets_no_second_email(db):
    db["stage"] = "REJECTED"  # e.g. a replayed message after the first one rejected it
    _, emails = run(db, "I bake bread and paint.")
    assert emails == []


def test_no_email_when_email_is_switched_off(db, monkeypatch):
    monkeypatch.setattr(main, "REJECTION_EMAIL_ENABLED", False)
    _, emails = run(db, "I bake bread and paint.")
    assert emails == []


def test_a_deleted_application_is_reported_as_gone(db):
    db["stage"] = None
    with pytest.raises(main.ApplicationGone):
        run(db, "Java")


def test_the_whole_job_description_counts_and_its_reasons_are_stored(db):
    db["skills"] = ["Java"]
    db["title"] = "Backend Engineer"
    db["description"] = "You will build microservices and REST APIs, deployed with Docker on AWS."
    update, _ = run(db, "Java developer. Built REST APIs and microservices, shipped with Docker.")
    # required 1/1 (0.7) + description 3/4 (0.2 x 0.75) + title 0/1 (0.1 x 0) = 85
    assert update[1] == 85.0
    assert update[2] == ["Java"]  # extracted_skills stays: the required skills found
    breakdown = json.loads(update[3])
    assert breakdown["description"] == {"matched": ["REST API", "Microservices", "Docker"], "missing": ["AWS"]}
    assert breakdown["title"] == {"matched": [], "missing": ["Backend"]}
    assert update[5] == ats.ADVANCED


def test_a_job_with_no_keywords_anywhere_goes_to_a_person(db):
    db["skills"], db["title"], db["description"] = [], "Associate", "Open position"
    update, emails = run(db, "I bake bread.")
    assert update[5] == ats.NEEDS_REVIEW
    assert emails == []


# ---------------------------------------------------------------- revising with AI evidence
class RescoreCursor:
    def __init__(self, row):
        self.row, self.sql = row, []

    def execute(self, sql, params=()):
        self.sql.append((" ".join(sql.split()), params))

    def fetchone(self):
        return self.row

    def ran(self, start):
        return [params for sql, params in self.sql if sql.startswith(start)]


SCORED = {
    "weights": {"required": 0.7, "description": 0.2, "title": 0.1},
    "required": {"matched": ["Java", "Docker"], "missing": []},
    "description": {"matched": [], "missing": []},
    "title": {"matched": [], "missing": []},
}
ALL_PROVEN = [{"skill": "Java", "verdict": "FOUND"}, {"skill": "Docker", "verdict": "FOUND"}]
NONE_PROVEN = [{"skill": "Java", "verdict": "NOT_FOUND"}, {"skill": "Docker", "verdict": "NOT_FOUND"}]


@pytest.fixture
def emails(monkeypatch):
    sent = {"queued": [], "cancelled": []}
    monkeypatch.setattr(main, "queue_rejection_email", lambda cur, app_id: sent["queued"].append(app_id))
    monkeypatch.setattr(main, "cancel_rejection_email", lambda cur, app_id: sent["cancelled"].append(app_id))
    return sent


def test_proof_that_the_keywords_were_hollow_rejects_an_untouched_application(emails):
    cur = RescoreCursor(("SCREENING", "APPLIED", ats.ADVANCED, json.dumps(SCORED), 60))
    assert main.rescore_with_evidence(cur, 9, NONE_PROVEN) == ats.REJECTED
    assert cur.ran("UPDATE applications SET match_score")[0][0] == 0.0
    assert cur.ran("UPDATE applications SET ats_decision")[0][0] == ats.REJECTED
    assert emails == {"queued": [9], "cancelled": []}
    sql = next(q for q, _ in cur.sql if q.startswith("UPDATE applications SET ats_decision"))
    assert "THEN 'APPLIED'" in sql  # the candidate sees APPLIED while the rejection waits, not SCREENING


def test_proof_lifts_an_automatic_rejection_and_takes_back_its_email(emails):
    hollow = {**SCORED, "required": {"matched": [], "missing": ["Java", "Docker"]}}
    cur = RescoreCursor(("REJECTED", "APPLIED", ats.REJECTED, hollow, 60))  # psycopg2 may return a dict
    assert main.rescore_with_evidence(cur, 9, ALL_PROVEN) == ats.ADVANCED
    assert cur.ran("UPDATE applications SET ats_decision")[0][-2] == "SCREENING"
    assert emails == {"queued": [], "cancelled": [9]}


def test_a_recruiters_move_stands_and_only_the_score_changes(emails):
    cur = RescoreCursor(("INTERVIEW", "SCREENING", ats.ADVANCED, json.dumps(SCORED), 60))
    assert main.rescore_with_evidence(cur, 9, NONE_PROVEN) is None
    assert cur.ran("UPDATE applications SET match_score")  # the score and reasons still update
    assert cur.ran("UPDATE applications SET ats_decision") == []
    assert emails == {"queued": [], "cancelled": []}


def test_an_overruled_rejection_is_never_revisited(emails):
    cur = RescoreCursor(("SCREENING", "REJECTED", "OVERRIDDEN", json.dumps(SCORED), 60))
    assert main.rescore_with_evidence(cur, 9, NONE_PROVEN) is None
    assert cur.ran("UPDATE applications SET ats_decision") == []


def test_evidence_that_agrees_changes_no_decision(emails):
    cur = RescoreCursor(("SCREENING", "APPLIED", ats.ADVANCED, json.dumps(SCORED), 60))
    assert main.rescore_with_evidence(cur, 9, ALL_PROVEN) is None
    assert cur.ran("UPDATE applications SET ats_decision") == []


@pytest.mark.parametrize("row", [None, ("APPLIED", None, ats.NEEDS_REVIEW, None, 60)])
def test_nothing_to_weigh_for_a_deleted_or_old_application(row, emails):
    cur = RescoreCursor(row)
    assert main.rescore_with_evidence(cur, 9, ALL_PROVEN) is None
    assert cur.ran("UPDATE") == []


def test_evidence_that_did_not_check_out_takes_the_decision_away_from_the_machine(emails):
    # The score alone would keep it advanced, but an unverified quote means a person decides.
    cur = RescoreCursor(("SCREENING", "APPLIED", ats.ADVANCED, json.dumps(SCORED), 60))
    assert main.rescore_with_evidence(cur, 9, ALL_PROVEN, force_review=True) == ats.NEEDS_REVIEW
    assert cur.ran("UPDATE applications SET ats_decision")[0][-2] == "APPLIED"


def test_a_forced_review_lifts_an_automatic_rejection_and_its_email(emails):
    hollow = {**SCORED, "required": {"matched": [], "missing": ["Java", "Docker"]}}
    cur = RescoreCursor(("REJECTED", "APPLIED", ats.REJECTED, json.dumps(hollow), 60))
    assert main.rescore_with_evidence(cur, 9, NONE_PROVEN, force_review=True) == ats.NEEDS_REVIEW
    assert emails == {"queued": [], "cancelled": [9]}
