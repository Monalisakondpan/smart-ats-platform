"""Logs: JSON lines with the request ID that came with the RabbitMQ message."""

import json
import logging
from types import SimpleNamespace

import main


class FakeChannel:
    def __init__(self):
        self.acked = []
        self.published = []

    def basic_ack(self, delivery_tag):
        self.acked.append(delivery_tag)

    def basic_publish(self, **kwargs):
        self.published.append(kwargs)


def deliver(headers, monkeypatch, process=lambda payload: "DONE"):
    """Runs one message through the worker with a fake channel; returns the channel."""
    monkeypatch.setattr(main, "process_resume_event", process)
    channel = FakeChannel()
    body = json.dumps({"applicationId": 1, "jobId": 1, "resumeFileName": "a.pdf"}).encode()
    main.handle_message(channel, SimpleNamespace(delivery_tag=7), SimpleNamespace(headers=headers), body)
    return channel


def json_line(message, request_id=None):
    record = logging.LogRecord("resume-engine", logging.INFO, __file__, 1, message, None, None)
    if request_id:
        record.request_id = request_id
    return json.loads(main.JsonFormatter().format(record))


def test_json_line_has_the_same_field_names_as_java():
    entry = json_line("Application #4 scored 50.0%", request_id="trace-1234abcd")
    assert entry["level"] == "INFO"
    assert entry["message"] == "Application #4 scored 50.0%"
    assert entry["requestId"] == "trace-1234abcd"
    assert "@timestamp" in entry and "logger_name" in entry


def test_quotes_in_a_message_cannot_break_out_of_the_json():
    entry = json_line('bad file "x"}, "level": "ERROR"')
    assert entry["level"] == "INFO"  # still ONE record, the fake field stayed inside the text


def test_the_request_id_from_the_message_is_used_while_processing(monkeypatch):
    seen = []
    channel = deliver({"x-request-id": "trace-1234abcd"}, monkeypatch,
                      process=lambda payload: seen.append(main.request_id_var.get()) or "DONE")
    assert seen == ["trace-1234abcd"]
    assert channel.acked == [7]
    assert main.request_id_var.get() is None  # cleared: the next message must not inherit it


def test_an_unsafe_request_id_is_ignored(monkeypatch):
    seen = []
    deliver({"x-request-id": 'x"}\n{"level":"ERROR'}, monkeypatch,
            process=lambda payload: seen.append(main.request_id_var.get()) or "DONE")
    assert seen == [None]


def test_a_retry_keeps_the_request_id(monkeypatch):
    def fail(payload):
        raise ConnectionError("database is down")

    monkeypatch.setattr(main.time, "sleep", lambda seconds: None)
    channel = deliver({"x-request-id": "trace-1234abcd"}, monkeypatch, process=fail)
    retry = channel.published[0]
    assert retry["routing_key"] == main.RESUME_QUEUE
    assert retry["properties"].headers == {"x-request-id": "trace-1234abcd", "retries": 1}
