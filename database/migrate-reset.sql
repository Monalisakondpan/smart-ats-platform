-- Forgot password, for an existing database. Safe to run more than once.

ALTER TABLE users ADD COLUMN IF NOT EXISTS session_version INT NOT NULL DEFAULT 0;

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
