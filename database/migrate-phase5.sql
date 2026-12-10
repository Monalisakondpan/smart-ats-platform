-- Run ONCE on an EXISTING database (keeps your data). Safe to run again.
-- Fresh database? Not needed: init.sql already contains this.
--

-- AI analysis (Phase 5): one row per application, filled by the AI worker in resume-engine.
-- It is a suggestion for the recruiter, never a decision: the stage only changes by a person.
-- status: PENDING = waiting | DONE = stored | FAILED = gave up after retries.
-- The table is also the AI worker's to-do list: it picks the next PENDING row that is due.
CREATE TABLE IF NOT EXISTS ai_analyses (
    application_id  INT PRIMARY KEY REFERENCES applications(id) ON DELETE CASCADE,
    status          VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'DONE', 'FAILED')),
    attempts        INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT now(),
    model           VARCHAR(100),
    prompt_version  VARCHAR(20),
    summary         TEXT,
    skills          JSONB,  -- [{"skill", "verdict": FOUND|NOT_FOUND|UNVERIFIED, "evidence"}]
    unverified_count INT,   -- "found" answers dropped because the quote was not in the resume
    error           TEXT,   -- why it failed (no resume content, never the model output)
    created_at      TIMESTAMP NOT NULL DEFAULT now(),
    updated_at      TIMESTAMP NOT NULL DEFAULT now()
);
-- The worker asks "which PENDING row is due next?": only those rows are in this index.
CREATE INDEX IF NOT EXISTS idx_ai_analyses_due ON ai_analyses(next_attempt_at) WHERE status = 'PENDING';

-- Resume search (Phase 5): each resume is split into short passages ("chunks"), stored with
-- an embedding (384 numbers that capture meaning, from a small model running inside
-- resume-engine) and a full-text index (exact words). Search combines both ("hybrid search").
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS resume_chunks (
    id             BIGSERIAL PRIMARY KEY,
    application_id INT NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
    chunk_no       INT NOT NULL,
    content        TEXT NOT NULL,
    embedding      vector(384) NOT NULL,
    content_tsv    tsvector GENERATED ALWAYS AS (to_tsvector('english', content)) STORED,
    UNIQUE (application_id, chunk_no)
);
-- Nearest-neighbour search by cosine distance (HNSW: fast approximate search on a graph).
CREATE INDEX IF NOT EXISTS idx_resume_chunks_embedding ON resume_chunks USING hnsw (embedding vector_cosine_ops);
CREATE INDEX IF NOT EXISTS idx_resume_chunks_tsv ON resume_chunks USING gin (content_tsv);

-- Resumes waiting to be split and embedded. The scorer adds a row; the indexer works through them.
CREATE TABLE IF NOT EXISTS search_index_queue (
    application_id  INT PRIMARY KEY REFERENCES applications(id) ON DELETE CASCADE,
    attempts        INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT now(),
    error           TEXT
);
