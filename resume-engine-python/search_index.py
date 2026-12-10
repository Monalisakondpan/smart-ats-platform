"""Resume search: split resumes into passages and turn text into embeddings, locally.

An embedding is a list of 384 numbers that captures what a text means: texts about the same
thing get similar numbers even with different words ("container orchestration" ~ "ran them on
Kubernetes"). The model (BAAI/bge-small-en-v1.5, 65 MB) runs inside this service on the CPU,
about 4 ms per passage, so resumes never leave our system for search.
"""

import os
import threading

from ai_analysis import redact

EMBEDDING_MODEL = "BAAI/bge-small-en-v1.5"
EMBEDDING_DIMENSIONS = 384  # must match vector(384) in database/init.sql
CHUNK_TARGET_CHARS = 200  # about one bullet point: a hit then shows the line that matters
MAX_CHUNKS = 60  # bounds the work (and the index) for one resume
MIN_CHUNK_CHARS = 20
MAX_QUERY_CHARS = 500


def chunk_text(text: str) -> list[str]:
    """Consecutive resume lines grouped into passages of up to about CHUNK_TARGET_CHARS.
    Contact details are removed first: they are not worth searching and need not be stored twice."""
    lines = [" ".join(line.split()) for line in redact(text).splitlines()]
    pieces = []
    for line in filter(None, lines):
        while len(line) > CHUNK_TARGET_CHARS:  # one very long line: cut at a sentence or word end
            cut = max(line.rfind(". ", 0, CHUNK_TARGET_CHARS) + 1, line.rfind(" ", 0, CHUNK_TARGET_CHARS))
            cut = cut if cut > CHUNK_TARGET_CHARS // 2 else CHUNK_TARGET_CHARS
            pieces.append(line[:cut].strip())
            line = line[cut:].strip()
        pieces.append(line)

    chunks, current = [], ""
    for piece in pieces:
        if current and len(current) + 1 + len(piece) > CHUNK_TARGET_CHARS:
            chunks.append(current)
            current = piece
        else:
            current = f"{current} {piece}".strip()
    if current:
        chunks.append(current)
    return [c for c in chunks if len(c) >= MIN_CHUNK_CHARS][:MAX_CHUNKS]


def to_pgvector(values) -> str:
    """The text form pgvector reads: '[0.1,0.2,...]'."""
    return "[" + ",".join(f"{float(v):.6f}" for v in values) + "]"


class Embedder:
    """Loads the model on first use (about a second from the copy baked into the image)."""

    def __init__(self, cache_dir: str | None = None):
        self.cache_dir = cache_dir or os.getenv("EMBEDDING_CACHE_DIR")
        self._model = None
        self._lock = threading.Lock()

    def _get(self):
        with self._lock:
            if self._model is None:
                from fastembed import TextEmbedding  # imported late: tests never load the model
                self._model = TextEmbedding(EMBEDDING_MODEL, cache_dir=self.cache_dir)
            return self._model

    def passages(self, texts: list[str]) -> list[list[float]]:
        return [list(map(float, v)) for v in self._get().embed(texts)]

    def query(self, text: str) -> list[float]:
        # bge models use a different instruction for questions than for passages
        return list(map(float, next(iter(self._get().query_embed(text[:MAX_QUERY_CHARS])))))
