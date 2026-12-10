"""Health endpoints: ready only when BOTH the database and the queue consumer work.

The real database and RabbitMQ are replaced with fakes, so these run anywhere in milliseconds.
TestClient is used without "with", so the app's startup (DB load, consumer thread) does not run.
"""

from contextlib import contextmanager

import pytest
from fastapi.testclient import TestClient

import main

client = TestClient(main.app)


@contextmanager
def working_db():
    class Cursor:
        def execute(self, _sql):
            pass

    yield Cursor()


@contextmanager
def broken_db():
    raise ConnectionError("database is down")
    yield  # pragma: no cover


@pytest.fixture(autouse=True)
def reset_consumer():
    main.connected_workers.clear()
    yield
    main.connected_workers.clear()


def test_live_checks_nothing_else(monkeypatch):
    monkeypatch.setattr(main, "db_cursor", broken_db)  # even with the database down...
    response = client.get("/health/live")
    assert response.status_code == 200  # ...the process is alive: do not restart it
    assert response.json() == {"status": "UP"}


def test_ready_when_database_and_queue_work(monkeypatch):
    monkeypatch.setattr(main, "db_cursor", working_db)
    main.connected_workers.add(1)
    response = client.get("/health/ready")
    assert response.status_code == 200
    assert response.json() == {"status": "UP", "checks": {"database": "UP", "queue": "UP"},
                               "workers": f"1/{main.SCORING_WORKERS}"}


def test_not_ready_when_database_is_down(monkeypatch):
    monkeypatch.setattr(main, "db_cursor", broken_db)
    main.connected_workers.add(1)
    response = client.get("/health/ready")
    assert response.status_code == 503
    assert response.json()["checks"] == {"database": "DOWN", "queue": "UP"}


def test_not_ready_when_queue_consumer_is_disconnected(monkeypatch):
    monkeypatch.setattr(main, "db_cursor", working_db)
    response = client.get("/health/ready")
    assert response.status_code == 503
    assert response.json()["checks"] == {"database": "UP", "queue": "DOWN"}
