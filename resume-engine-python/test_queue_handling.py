"""Failure handling: retries wait in RabbitMQ (not in the worker), poison messages get parked,
and parked resumes can be sent back."""

import json
from types import SimpleNamespace

import pytest

import main
import replay_failed

BODY = json.dumps({"applicationId": 4, "jobId": 1, "resumeFileName": "a.pdf"}).encode()


class FakeChannel:
    def __init__(self, waiting=None):
        self.acked, self.published = [], []
        self.waiting = list(waiting or [])  # (properties, body) pairs in a queue, for basic_get

    def basic_ack(self, delivery_tag):
        self.acked.append(delivery_tag)

    def basic_publish(self, **kwargs):
        self.published.append(kwargs)

    def basic_get(self, queue, auto_ack):
        if not self.waiting:
            return None, None, None
        properties, body = self.waiting.pop(0)
        return SimpleNamespace(delivery_tag=len(self.acked) + 1), properties, body


@pytest.fixture
def marked(monkeypatch):
    """Application ids the worker marked FAILED (no database in unit tests)."""
    ids = []
    monkeypatch.setattr(main, "mark_failed", lambda body: ids.append(json.loads(body)["applicationId"]))
    return ids


def deliver(monkeypatch, headers, process):
    monkeypatch.setattr(main, "process_resume_event", process)
    channel = FakeChannel()
    main.handle_message(channel, SimpleNamespace(delivery_tag=7), SimpleNamespace(headers=headers), BODY)
    return channel


def database_down(payload):
    raise ConnectionError("database is down")


def test_a_temporary_failure_waits_in_rabbitmq_not_in_the_worker(monkeypatch, marked):
    def no_sleeping(seconds):
        raise AssertionError("the worker must not sleep: it would block every other resume")

    monkeypatch.setattr(main.time, "sleep", no_sleeping)
    channel = deliver(monkeypatch, {"retries": 2}, database_down)

    assert [m["routing_key"] for m in channel.published] == [main.RETRY_QUEUE]
    assert channel.published[0]["properties"].headers["retries"] == 3
    assert channel.acked == [7]  # the worker is free for the next resume at once
    assert marked == []


def test_after_the_last_retry_it_is_parked_with_the_reason(monkeypatch, marked):
    channel = deliver(monkeypatch, {"retries": main.MAX_RETRIES}, database_down)

    parked = channel.published[0]
    assert parked["routing_key"] == main.FAILED_QUEUE
    assert parked["properties"].headers["error"] == "Gave up after 5 retries: database is down"
    assert marked == [4]  # the dashboard shows "Scoring failed" instead of "Scoring..." forever
    assert channel.acked == [7]


def test_a_message_that_was_in_progress_during_two_crashes_is_parked_untouched(monkeypatch, marked):
    def crash_again(payload):
        raise AssertionError("must not be processed a third time")

    channel = deliver(monkeypatch, {"x-delivery-count": 2, "x-request-id": "trace-1234abcd"}, crash_again)

    parked = channel.published[0]
    assert parked["routing_key"] == main.FAILED_QUEUE
    assert "stopped or lost its connection" in parked["properties"].headers["error"]
    assert "x-delivery-count" not in parked["properties"].headers  # RabbitMQ's count stays with the old copy
    assert parked["properties"].headers["x-request-id"] == "trace-1234abcd"
    assert marked == [4]


def test_one_interruption_is_given_another_chance(monkeypatch, marked):
    channel = deliver(monkeypatch, {"x-delivery-count": 1}, lambda payload: "DONE")
    assert channel.published == [] and channel.acked == [7] and marked == []


def test_a_permanent_failure_is_parked_at_once(monkeypatch, marked):
    def broken(payload):
        raise main.PermanentError("File not found: a.pdf")

    channel = deliver(monkeypatch, {}, broken)
    assert channel.published[0]["routing_key"] == main.FAILED_QUEUE
    assert channel.published[0]["properties"].headers["error"] == "Permanent failure: File not found: a.pdf"


def test_replay_sends_parked_resumes_back_with_a_fresh_start(monkeypatch):
    pending = []
    monkeypatch.setattr(replay_failed, "set_pending", lambda body: pending.append(json.loads(body)["applicationId"]))
    parked = SimpleNamespace(headers={"x-request-id": "trace-1234abcd", "retries": 5, "error": "database is down",
                                      "x-death": [{"reason": "rejected"}]})
    channel = FakeChannel(waiting=[(parked, BODY), (parked, BODY)])

    assert replay_failed.replay(channel, limit=None) == 2

    assert [m["routing_key"] for m in channel.published] == [main.RESUME_QUEUE] * 2
    assert channel.published[0]["properties"].headers == {"x-request-id": "trace-1234abcd"}
    assert pending == [4, 4]
    assert channel.acked == [1, 2]


def test_replay_respects_the_limit(monkeypatch):
    monkeypatch.setattr(replay_failed, "set_pending", lambda body: None)
    channel = FakeChannel(waiting=[(SimpleNamespace(headers={}), BODY)] * 3)
    assert replay_failed.replay(channel, limit=2) == 2
    assert len(channel.waiting) == 1


def test_replay_with_the_database_down_confirms_nothing(monkeypatch):
    def down(body):
        raise ConnectionError("database is down")

    monkeypatch.setattr(replay_failed, "set_pending", down)
    channel = FakeChannel(waiting=[(SimpleNamespace(headers={}), BODY)])
    with pytest.raises(ConnectionError):
        replay_failed.replay(channel, limit=None)
    assert channel.acked == [] and channel.published == []  # RabbitMQ keeps it parked


def test_the_listing_explains_why_each_one_was_parked():
    ours = SimpleNamespace(headers={"error": "Permanent failure: File not found: a.pdf"})
    rabbits = SimpleNamespace(headers={"x-death": [{"reason": "delivery_limit"}]})
    assert replay_failed.describe(ours, BODY) == "application #4: Permanent failure: File not found: a.pdf"
    assert replay_failed.describe(rabbits, BODY) == "application #4: parked by RabbitMQ (delivery_limit)"
    assert replay_failed.describe(SimpleNamespace(headers=None), b"not json").startswith("unreadable message")


def test_a_deleted_application_is_dropped_quietly_not_parked(monkeypatch, marked):
    """The candidate erased their account while the resume waited: nothing to score, no alarm."""
    def gone(payload):
        raise main.ApplicationGone("Application #4 was deleted")

    before = main.RESUMES_PROCESSED.labels(outcome="deleted")._value.get()
    failed_before = main.RESUMES_PROCESSED.labels(outcome="failed")._value.get()
    channel = deliver(monkeypatch, {}, gone)

    assert channel.published == []  # not parked, so the ResumesParkedAsFailed alert stays quiet
    assert channel.acked == [7]
    assert marked == []  # there is no row to mark FAILED
    assert main.RESUMES_PROCESSED.labels(outcome="deleted")._value.get() == before + 1
    assert main.RESUMES_PROCESSED.labels(outcome="failed")._value.get() == failed_before


def test_a_missing_file_of_a_deleted_application_means_gone(monkeypatch, tmp_path):
    monkeypatch.setattr(main, "UPLOADS_DIR", tmp_path.resolve())
    monkeypatch.setattr(main, "application_exists", lambda application_id: False)

    with pytest.raises(main.ApplicationGone):
        main.process_resume_event({"applicationId": 4, "jobId": 1, "resumeFileName": "a.pdf"})


def test_a_missing_file_of_a_live_application_is_still_a_real_failure(monkeypatch, tmp_path):
    monkeypatch.setattr(main, "UPLOADS_DIR", tmp_path.resolve())
    monkeypatch.setattr(main, "application_exists", lambda application_id: True)

    with pytest.raises(main.PermanentError, match="File not found"):
        main.process_resume_event({"applicationId": 4, "jobId": 1, "resumeFileName": "a.pdf"})
