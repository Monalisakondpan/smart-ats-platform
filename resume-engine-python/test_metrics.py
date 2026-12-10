"""Metrics: every resume message is counted by outcome, and /metrics/ publishes them."""

from fastapi.testclient import TestClient
from prometheus_client import REGISTRY

import main
from test_logging import deliver


def count(outcome):
    # Counters live for the whole test run, so each test compares before/after.
    return REGISTRY.get_sample_value("ats_resumes_processed_total", {"outcome": outcome}) or 0.0


def test_a_scored_resume_counts_as_done_and_is_timed(monkeypatch):
    before, timed_before = count("done"), REGISTRY.get_sample_value("ats_resume_processing_seconds_count") or 0
    deliver({}, monkeypatch, process=lambda payload: "DONE")
    assert count("done") == before + 1
    assert REGISTRY.get_sample_value("ats_resume_processing_seconds_count") == timed_before + 1


def test_a_scanned_pdf_counts_as_no_text(monkeypatch):
    before = count("no_text")
    deliver({}, monkeypatch, process=lambda payload: "NO_TEXT")
    assert count("no_text") == before + 1


def test_a_permanent_failure_counts_as_failed(monkeypatch):
    def broken(payload):
        raise main.PermanentError("not a real PDF")

    monkeypatch.setattr(main, "mark_failed", lambda body: None)  # no database in unit tests
    before = count("failed")
    deliver({}, monkeypatch, process=broken)
    assert count("failed") == before + 1


def test_a_temporary_failure_counts_as_retried(monkeypatch):
    def flaky(payload):
        raise ConnectionError("database is down")

    monkeypatch.setattr(main.time, "sleep", lambda seconds: None)
    before = count("retried")
    deliver({}, monkeypatch, process=flaky)
    assert count("retried") == before + 1


def test_metrics_page_is_in_prometheus_format():
    response = TestClient(main.app).get("/metrics/")
    assert response.status_code == 200
    assert "ats_resumes_processed_total" in response.text
    assert "ats_resume_processing_seconds_bucket" in response.text
