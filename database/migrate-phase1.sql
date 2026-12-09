-- Run ONCE on an EXISTING database (keeps your data). Safe to run again.
-- Fresh database? Not needed: init.sql already contains this.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Hash every password that is not already a bcrypt hash.
-- DEV ONLY: all existing users get the password  ChangeMe123!
UPDATE users
SET password_hash = crypt('ChangeMe123!', gen_salt('bf', 10))
WHERE password_hash NOT LIKE '$2%';

-- Emails are compared in lower case
CREATE UNIQUE INDEX IF NOT EXISTS idx_users_email_lower ON users (lower(email));