"""Resume search indexing, without loading the real model: a fake embedder returns fixed vectors."""

from contextlib import contextmanager

import pytest
from fastapi.testclient import TestClient

import main
import search_index

RESUME = """Ravi Kumar
ravi.kumar@example.com | +91 91234 56789
Experience
- Built order-management REST services in Java 17 using Spring Boot and JPA.
- Containerised the services with Docker and ran them on Kubernetes.
- Tuned slow MySQL queries and designed the reporting schema.
"""


# ---------------------------------------------------------------- splitting
def test_lines_are_grouped_into_passages_of_bounded_size():
    chunks = search_index.chunk_text(RESUME)
    assert chunks, "a normal resume gives passages"
    assert all(len(c) <= search_index.CHUNK_TARGET_CHARS for c in chunks)
    joined = " ".join(chunks)
    assert "Java 17 using Spring Boot" in joined and "ran them on Kubernetes" in joined


def test_contact_details_are_not_indexed():
    joined = " ".join(search_index.chunk_text(RESUME))
    assert "ravi.kumar@example.com" not in joined and "91234" not in joined


def test_a_very_long_line_is_cut_at_a_word_end():
    line = "Worked on " + "distributed payment systems and fraud detection " * 30
    chunks = search_index.chunk_text(line)
    assert len(chunks) > 1
    assert all(len(c) <= search_index.CHUNK_TARGET_CHARS for c in chunks)
    assert all(not c.endswith(("distribut", "paym")) for c in chunks)  # no word cut in half


def test_tiny_fragments_and_empty_text_give_no_passages():
    assert search_index.chunk_text("") == []
    assert search_index.chunk_text("\n\n  \n") == []
    assert search_index.chunk_text("CV") == []


def test_the_number_of_passages_is_capped():
    lines = "\n".join(f"Project {i}: " + "built a service " * 20 for i in range(500))
    assert len(search_index.chunk_text(lines)) == search_index.MAX_CHUNKS


def test_vectors_are_written_the_way_pgvector_reads_them():
    assert search_index.to_pgvector([0.5, -1, 0.1234567]) == "[0.500000,-1.000000,0.123457]"


# ---------------------------------------------------------------- the indexer step
class FakeEmbedder:
    def __init__(self, fail=False):
        self.fail = fail

    def passages(self, texts):
        if self.fail:
            raise RuntimeError("model broke")
        return [[0.1] * search_index.EMBEDDING_DIMENSIONS for _ in texts]

    def query(self, text):
        return [0.2] * search_index.EMBEDDING_DIMENSIONS


@pytest.fixture
def db(monkeypatch):
    store = {"sql": [], "row": ("r.pdf",)}

    class Cursor:
        def execute(self, sql, params=()):
            store["sql"].append((" ".join(sql.split()), params))

        def fetchone(self):
            return store["row"]

    @contextmanager
    def fake_cursor():
        yield Cursor()

    monkeypatch.setattr(main, "db_cursor", fake_cursor)
    monkeypatch.setattr(main, "resume_path", lambda name: name)
    monkeypatch.setattr(main, "extract_text_from_pdf", lambda path: RESUME)
    return store


def test_indexing_replaces_the_old_passages_and_clears_the_queue(db, monkeypatch):
    monkeypatch.setattr(main, "embedder", FakeEmbedder())
    assert main.index_resume(41, 1) == "done"

    statements = [sql for sql, _ in db["sql"]]
    assert statements[1] == "DELETE FROM resume_chunks WHERE application_id = %s;"
    inserts = [params for sql, params in db["sql"] if sql.startswith("INSERT INTO resume_chunks")]
    assert len(inserts) == len(search_index.chunk_text(RESUME))
    assert inserts[0][0:2] == (41, 0) and inserts[0][3].startswith("[0.100000,")
    assert statements[-1] == "DELETE FROM search_index_queue WHERE application_id = %s;"


def test_a_failure_is_retried_later_then_given_up(db, monkeypatch):
    monkeypatch.setattr(main, "embedder", FakeEmbedder(fail=True))
    assert main.index_resume(41, 1) == "retried"
    assert main.index_resume(41, main.INDEX_MAX_ATTEMPTS) == "failed"
    sql, params = db["sql"][-1]
    assert sql.startswith("UPDATE search_index_queue SET error")
    assert params[1] == main.INDEX_MAX_ATTEMPTS  # never picked again, but the row stays visible


def test_a_deleted_application_is_given_up_at_once(db, monkeypatch):
    monkeypatch.setattr(main, "embedder", FakeEmbedder())
    db["row"] = None
    assert main.index_resume(41, 1) == "failed"


# ---------------------------------------------------------------- the embed endpoint (for Java)
def test_a_search_question_is_embedded(monkeypatch):
    monkeypatch.setattr(main, "embedder", FakeEmbedder())
    response = TestClient(main.app).post("/internal/embed", json={"text": "who knows Kubernetes?"})
    assert response.status_code == 200
    body = response.json()
    assert body["model"] == search_index.EMBEDDING_MODEL
    assert len(body["embedding"]) == search_index.EMBEDDING_DIMENSIONS


@pytest.mark.parametrize("payload", [{"text": ""}, {"text": "x" * 501}, {}])
def test_empty_or_huge_questions_are_refused(monkeypatch, payload):
    monkeypatch.setattr(main, "embedder", FakeEmbedder())
    assert TestClient(main.app).post("/internal/embed", json=payload).status_code == 422


def test_a_broken_model_gives_503_not_a_crash(monkeypatch):
    class Broken:
        def query(self, text):
            raise RuntimeError("no model")

    monkeypatch.setattr(main, "embedder", Broken())
    assert TestClient(main.app).post("/internal/embed", json={"text": "java"}).status_code == 503
