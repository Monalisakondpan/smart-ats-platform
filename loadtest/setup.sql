-- Load-test data: its own recruiter and job, so real recruiters' dashboards are not flooded.
-- Safe to run again. Afterwards, loadtest/teardown.sql closes the job.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

INSERT INTO users (full_name, email, password_hash, role)
VALUES ('Load Test Recruiter', 'loadtest-recruiter@smartats.com',
        crypt('LoadTest-Recruiter-1', gen_salt('bf', 10)), 'RECRUITER')
ON CONFLICT (email) DO NOTHING;

INSERT INTO jobs (recruiter_id, title, description, required_skills, status)
SELECT id, 'Load Test Job', 'Created by loadtest/setup.sql', ARRAY['Java', 'Spring Boot', 'Docker', 'PostgreSQL'], 'OPEN'
FROM users
WHERE email = 'loadtest-recruiter@smartats.com'
  AND NOT EXISTS (SELECT 1 FROM jobs WHERE title = 'Load Test Job' AND status = 'OPEN');

-- The job id, for k6 (JOB_ID)
SELECT id FROM jobs WHERE title = 'Load Test Job' AND status = 'OPEN';
