-- 0. pgcrypto: lets the seed data below store real bcrypt password hashes
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Users Table (Recruiters & Candidates)
CREATE TABLE users (
    id SERIAL PRIMARY KEY,
    full_name VARCHAR(100) NOT NULL,
    email VARCHAR(150) UNIQUE NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(20) CHECK (role IN ('RECRUITER', 'CANDIDATE')) NOT NULL,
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
    applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(job_id, candidate_id)
);

-- 4. Performance Indexes
CREATE INDEX idx_applications_job_score ON applications(job_id, match_score DESC);
CREATE INDEX idx_applications_candidate ON applications(candidate_id);
CREATE INDEX idx_jobs_status ON jobs(status);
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