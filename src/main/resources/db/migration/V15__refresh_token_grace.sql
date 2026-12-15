-- After a refresh token is rotated, the one it replaced is still accepted for a short grace period
-- (auth.refresh-token.reuse-grace) and answered with the current tokens, so a client whose refresh
-- response was lost, or that refreshed twice at once, is not logged out. Flyway runs before
-- Hibernate adds columns, so the columns are added here too.
ALTER TABLE user_auth_sessions
    ADD COLUMN IF NOT EXISTS previous_refresh_token TEXT,
    ADD COLUMN IF NOT EXISTS refresh_token_rotated_at_ts BIGINT;

-- A refresh whose token is not the current one looks it up here.
CREATE INDEX IF NOT EXISTS idx_uas_previous_refresh_token
    ON user_auth_sessions (previous_refresh_token);
