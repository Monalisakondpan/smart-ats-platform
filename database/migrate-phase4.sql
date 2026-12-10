-- Run ONCE on an EXISTING database (keeps your data). Safe to run again.
-- Fresh database? Not needed: init.sql already contains this.
--
-- Phase 4: indexes that match how the lists are now read, one page at a time.
-- The new indexes start with the same columns as the old ones, so the old ones are no longer needed.

CREATE INDEX IF NOT EXISTS idx_applications_job_rank
    ON applications(job_id, match_score DESC, applied_at, id);
CREATE INDEX IF NOT EXISTS idx_applications_candidate_recent
    ON applications(candidate_id, applied_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_jobs_status_recent
    ON jobs(status, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_jobs_recruiter_recent
    ON jobs(recruiter_id, status, created_at DESC, id DESC);

DROP INDEX IF EXISTS idx_applications_job_score;
DROP INDEX IF EXISTS idx_applications_candidate;
DROP INDEX IF EXISTS idx_jobs_status;

-- Delayed rejection notice: remember the stage before the last change, and when it changed.
ALTER TABLE applications ADD COLUMN IF NOT EXISTS previous_stage VARCHAR(30)
    CHECK (previous_stage IN ('APPLIED', 'SCREENING', 'INTERVIEW', 'OFFER', 'REJECTED'));
ALTER TABLE applications ADD COLUMN IF NOT EXISTS stage_changed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP;
-- Existing rows: the exact time is unknown, so use the application time. Rejections made before
-- this change are therefore already "old" and shown to the candidate, as they were before.
UPDATE applications SET stage_changed_at = applied_at WHERE stage_changed_at IS NULL;
