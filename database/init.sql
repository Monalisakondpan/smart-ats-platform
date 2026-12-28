-- 0. pgcrypto: lets the seed data below store real bcrypt password hashes
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Users Table (Recruiters & Candidates)
CREATE TABLE users (
    id SERIAL PRIMARY KEY,
    full_name VARCHAR(100) NOT NULL,
    email VARCHAR(150) UNIQUE NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(20) CHECK (role IN ('RECRUITER', 'CANDIDATE')) NOT NULL,
    -- Goes up by one when the password is reset; every login token carries it, so older tokens stop working.
    session_version INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- 2. Jobs Table
-- No ON DELETE CASCADE: deleting a recruiter must never silently wipe jobs and applications.
CREATE TABLE jobs (
    id SERIAL PRIMARY KEY,
    recruiter_id INT NOT NULL REFERENCES users(id),
    title VARCHAR(150) NOT NULL,
    description TEXT NOT NULL,
    required_skills TEXT[] NOT NULL,
    status VARCHAR(20) DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    -- The ATS pass mark: a resume matching at least this % of the job moves on by itself.
    pass_mark INT NOT NULL DEFAULT 60 CHECK (pass_mark BETWEEN 0 AND 100),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- 3. Applications Table
-- parse_status: PENDING = waiting for Python | DONE = scored | NO_TEXT = scanned PDF, read it yourself
--               FAILED  = could not be scored
CREATE TABLE applications (
    id SERIAL PRIMARY KEY,
    job_id INT NOT NULL REFERENCES jobs(id),
    candidate_id INT NOT NULL REFERENCES users(id),
    resume_file_path VARCHAR(255) NOT NULL,
    stage VARCHAR(30) DEFAULT 'APPLIED'
        CHECK (stage IN ('APPLIED', 'SCREENING', 'INTERVIEW', 'OFFER', 'REJECTED')),
    parse_status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (parse_status IN ('PENDING', 'DONE', 'NO_TEXT', 'FAILED')),
    match_score NUMERIC(5, 2) DEFAULT 0.00,
    extracted_skills TEXT[],
    -- Why it scored so: matched and missing keywords from the required skills, the description
    -- and the title, with the weights used (see resume-engine-python/jd_keywords.py).
    score_breakdown JSONB,
    applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    -- The stage before the last change, and when it changed. A rejection is shown to the
    -- candidate only some time after it was made; until then they keep seeing previous_stage.
    previous_stage VARCHAR(30)
        CHECK (previous_stage IN ('APPLIED', 'SCREENING', 'INTERVIEW', 'OFFER', 'REJECTED')),
    stage_changed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    -- What the ATS decided once the resume was scored (NULL = not scored yet).
    -- OVERRIDDEN = a recruiter moved an automatic rejection back to screening.
    ats_decision VARCHAR(20)
        CHECK (ats_decision IN ('ADVANCED', 'NEEDS_REVIEW', 'REJECTED', 'OVERRIDDEN')),
    UNIQUE(job_id, candidate_id)
);

-- 4. Performance Indexes
-- Each list is read one page at a time (ORDER BY ... LIMIT/OFFSET). An index that matches the
-- filter AND the order lets Postgres read just that page from the index, instead of loading
-- every matching row and sorting it first.
-- Ranked candidates of one job: best score, then earliest, then id
CREATE INDEX idx_applications_job_rank ON applications(job_id, match_score DESC, applied_at, id);
-- A candidate's own applications: newest first
CREATE INDEX idx_applications_candidate_recent ON applications(candidate_id, applied_at DESC, id DESC);
-- Public job board: open jobs, newest first
CREATE INDEX idx_jobs_status_recent ON jobs(status, created_at DESC, id DESC);
-- A recruiter's own open jobs, newest first
CREATE INDEX idx_jobs_recruiter_recent ON jobs(recruiter_id, status, created_at DESC, id DESC);
-- Emails are compared in lower case: blocks "Asha@x.com" and "asha@x.com" being two accounts
CREATE UNIQUE INDEX idx_users_email_lower ON users (lower(email));

-- 5. Seed Initial test data
-- DEV ONLY: both users log in with the password  ChangeMe123!
-- crypt(..., gen_salt('bf', 10)) makes the same kind of bcrypt hash that Spring creates,
-- so the plain password is never stored.
INSERT INTO users (full_name, email, password_hash, role) VALUES
('Priya Sharma', 'recruiter@smartats.com', crypt('ChangeMe123!', gen_salt('bf', 10)), 'RECRUITER'),
('Rahul Verma', 'rahul@example.com', crypt('ChangeMe123!', gen_salt('bf', 10)), 'CANDIDATE');

INSERT INTO jobs (recruiter_id, title, description, required_skills) VALUES
(1, 'Backend Software Engineer', 'Looking for a strong backend developer with microservices experience.', ARRAY['Java', 'Spring Boot', 'PostgreSQL', 'Docker']);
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

-- Notifications outbox (Phase 6). A stage change writes its email and webhook here IN THE SAME
-- TRANSACTION, so a notification can never be lost or sent for a change that rolled back.
-- A background sender delivers due rows, retrying with growing pauses. Rejection emails get the
-- same delay as the candidate portal (deliver_after), so an email never reveals it early.
CREATE TABLE IF NOT EXISTS outbox_events (
    id              BIGSERIAL PRIMARY KEY,
    channel         VARCHAR(10) NOT NULL CHECK (channel IN ('EMAIL', 'WEBHOOK')),
    application_id  INT NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
    payload         JSONB NOT NULL,
    deliver_after   TIMESTAMP NOT NULL,  -- also a lease: set into the future while a sender works on it
    attempts        INT NOT NULL DEFAULT 0,
    status          VARCHAR(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    last_error      VARCHAR(300),
    created_at      TIMESTAMP NOT NULL,
    sent_at         TIMESTAMP
);
-- The sender's question, "what is due?", reads only this small index.
CREATE INDEX IF NOT EXISTS idx_outbox_due ON outbox_events (deliver_after) WHERE status = 'PENDING';

-- Forgot password: one row per reset link. Only the SHA-256 hash of the link's secret is stored,
-- so someone who reads this table (a backup, a support query) still cannot reset anyone's password.
-- A link works once (used_at) and only until expires_at. Deleting a user deletes their links.
CREATE TABLE IF NOT EXISTS password_reset_tokens (
    id BIGSERIAL PRIMARY KEY,
    user_id INT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMP NOT NULL,
    used_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_password_reset_user ON password_reset_tokens (user_id, created_at);
