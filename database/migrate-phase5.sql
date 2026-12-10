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

-- AI suggestions awaiting a person's approval (Phase 5). The assistant may only PROPOSE moving a
-- candidate forward; nothing changes until the job's recruiter approves. Every row is kept as
-- the record of what the AI proposed, why, and who decided what, when.
CREATE TABLE IF NOT EXISTS ai_suggestions (
    id              SERIAL PRIMARY KEY,
    application_id  INT NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
    from_stage      VARCHAR(50) NOT NULL,          -- the stage when it was proposed
    to_stage        VARCHAR(50) NOT NULL
        CHECK (to_stage IN ('SCREENING', 'INTERVIEW')), -- never REJECTED or OFFER
    reason          TEXT NOT NULL,
    model           VARCHAR(100) NOT NULL,
    requested_by    INT NOT NULL REFERENCES users(id), -- the recruiter whose question led to it
    status          VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'APPROVED', 'DECLINED', 'OUTDATED')),
    decided_by      INT REFERENCES users(id),
    decided_at      TIMESTAMP,
    created_at      TIMESTAMP NOT NULL
);
-- At most one open suggestion per application, enforced by the database.
CREATE UNIQUE INDEX IF NOT EXISTS idx_ai_suggestions_one_pending
    ON ai_suggestions (application_id) WHERE status = 'PENDING';
