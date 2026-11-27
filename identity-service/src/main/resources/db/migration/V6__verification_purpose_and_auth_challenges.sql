-- Purpose-scoped verification codes, password reset / login OTP auth challenges, and per-account refresh-token revocation.

ALTER TABLE verification_challenge ADD COLUMN purpose text;

UPDATE verification_challenge
   SET purpose = CASE WHEN channel = 'EMAIL' THEN 'EMAIL_VERIFICATION' ELSE 'PHONE_VERIFICATION' END;

ALTER TABLE verification_challenge ALTER COLUMN purpose SET NOT NULL;
ALTER TABLE verification_challenge
    ADD CONSTRAINT verification_challenge_purpose_check
    CHECK (purpose IN ('EMAIL_VERIFICATION', 'PHONE_VERIFICATION', 'PASSWORD_RESET', 'EMAIL_OTP'));

DROP INDEX verification_challenge_latest_idx;
CREATE INDEX verification_challenge_latest_idx
    ON verification_challenge (account_id, purpose, created_at DESC, id DESC);

-- Speeds up revoking every live session when a password is reset.
CREATE INDEX refresh_token_account_active_idx
    ON refresh_token (account_id) WHERE revoked_at IS NULL;

-- Short-lived single-use opaque tokens for multi-step flows (password reset token, login email-OTP challenge).
-- Only the SHA-256 hash is stored; consumption is an atomic conditional UPDATE.
CREATE TABLE auth_challenge (
    id          uuid        PRIMARY KEY,
    token_hash  text        NOT NULL UNIQUE,
    account_id  uuid        NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    purpose     text        NOT NULL CHECK (purpose IN ('PASSWORD_RESET', 'LOGIN_OTP')),
    auth_method text,
    expires_at  timestamptz NOT NULL,
    consumed_at timestamptz,
    created_at  timestamptz NOT NULL
);

CREATE INDEX auth_challenge_expires_idx ON auth_challenge (expires_at);
CREATE INDEX auth_challenge_account_purpose_idx ON auth_challenge (account_id, purpose, created_at DESC);
