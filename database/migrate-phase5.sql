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
