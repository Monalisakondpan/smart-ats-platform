"""Database connections are reused, and a dead or broken one is never handed out again."""

import psycopg2
import pytest

import main


class FakeConnection:
    opened = 0

    def __init__(self):
        FakeConnection.opened += 1
        self.closed = 0  # psycopg2 uses 0 for "open"
        self.dead = False  # e.g. the database restarted while it was idle

    def cursor(self):
        return FakeCursor(self)

    def rollback(self):
        pass

    def close(self):
        self.closed = 1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class FakeCursor:
    def __init__(self, conn):
        self.conn = conn

    def execute(self, sql, params=None):
        if self.conn.dead:
            raise psycopg2.OperationalError("server closed the connection unexpectedly")

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


@pytest.fixture(autouse=True)
def fake_database(monkeypatch):
    FakeConnection.opened = 0
    monkeypatch.setattr(main, "_connect", FakeConnection)
    while not main._idle_connections.empty():
        main._idle_connections.get_nowait()


def use_once():
    with main.db_cursor() as cur:
        cur.execute("SELECT 1")
        return cur.conn


def test_a_connection_is_reused_instead_of_opened_every_time():
    first = use_once()
    assert use_once() is first
    assert FakeConnection.opened == 1


def test_a_connection_that_died_while_idle_is_replaced_before_use():
    first = use_once()
    first.dead = True  # the database restarted
    second = use_once()
    assert second is not first and first.closed
    assert FakeConnection.opened == 2


def test_a_connection_that_failed_during_use_is_closed_not_reused():
    with pytest.raises(psycopg2.OperationalError), main.db_cursor() as cur:
        cur.conn.dead = True
        cur.execute("UPDATE applications SET stage = 'SCREENING'")
    assert main._idle_connections.empty()
    assert use_once() is not None and FakeConnection.opened == 2


def test_a_business_error_keeps_the_connection():
    with pytest.raises(main.PermanentError), main.db_cursor():
        raise main.PermanentError("Job #9 not found")  # rolled back, but the connection is fine
    use_once()
    assert FakeConnection.opened == 1


def test_never_waits_when_all_connections_are_busy():
    with main.db_cursor(), main.db_cursor(), main.db_cursor():
        pass  # three at once: extra connections are opened, not waited for
    assert FakeConnection.opened == 3
    assert main._idle_connections.qsize() == main.SCORING_WORKERS + 1  # the rest were closed
