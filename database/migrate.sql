ALTER TABLE applications
    ADD COLUMN IF NOT EXISTS parse_status VARCHAR(20) NOT NULL DEFAULT 'PENDING';

ALTER TABLE applications DROP CONSTRAINT IF EXISTS applications_parse_status_check;
ALTER TABLE applications
    ADD CONSTRAINT applications_parse_status_check
    CHECK (parse_status IN ('PENDING', 'DONE', 'NO_TEXT', 'FAILED'));

-- Applications that were already scored before this change
UPDATE applications SET parse_status = 'DONE' WHERE parse_status = 'PENDING' AND match_score > 0;

CREATE INDEX IF NOT EXISTS idx_applications_candidate ON applications(candidate_id);

-- Remove dangerous cascade deletes
ALTER TABLE jobs DROP CONSTRAINT IF EXISTS jobs_recruiter_id_fkey;
ALTER TABLE jobs ADD CONSTRAINT jobs_recruiter_id_fkey FOREIGN KEY (recruiter_id) REFERENCES users(id);

ALTER TABLE applications DROP CONSTRAINT IF EXISTS applications_job_id_fkey;
ALTER TABLE applications ADD CONSTRAINT applications_job_id_fkey FOREIGN KEY (job_id) REFERENCES jobs(id);

ALTER TABLE applications DROP CONSTRAINT IF EXISTS applications_candidate_id_fkey;
ALTER TABLE applications ADD CONSTRAINT applications_candidate_id_fkey FOREIGN KEY (candidate_id) REFERENCES users(id);