-- Email verification, canonical emails, login lockout and phone verification (ADR-0015).

ALTER TABLE account
    ADD COLUMN email_canonical   text,                                  -- filled by V3, constrained by V4
    ADD COLUMN email_verified_at timestamptz,                           -- null: the account cannot log in
    ADD COLUMN login_attempts    integer NOT NULL DEFAULT 0 CHECK (login_attempts >= 0),
    ADD COLUMN locked_until      timestamptz,
    ADD COLUMN phone             text UNIQUE;                           -- E.164; set only once verified

-- Accounts registered before verification existed keep logging in.
UPDATE account SET email_verified_at = created_at;

-- One-time codes. Only the hash is stored; the newest challenge per (account, channel) is the one that counts.
CREATE TABLE verification_challenge (
    id          uuid        PRIMARY KEY,
    account_id  uuid        NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    channel     text        NOT NULL CHECK (channel IN ('EMAIL', 'PHONE')),
    target      text        NOT NULL,                                   -- canonical email or E.164 phone
    code_hash   text        NOT NULL,
    attempts    integer     NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    expires_at  timestamptz NOT NULL,
    consumed_at timestamptz,
    created_at  timestamptz NOT NULL
);

CREATE INDEX verification_challenge_latest_idx ON verification_challenge (account_id, channel, created_at DESC);

-- Codes sent per scope and day: ACCOUNT:<id>:<channel>, TARGET:<channel>:<target>, BUDGET:PHONE.
-- Claimed with a conditional upsert, like voting.vote_quota_usage (ADR-0004).
CREATE TABLE verification_send_usage (
    scope_key text    NOT NULL,
    day       date    NOT NULL,
    used      integer NOT NULL CHECK (used > 0),
    PRIMARY KEY (scope_key, day)
);

-- Phones an account let go of. Another account cannot bind one until its quarantine has passed.
CREATE TABLE phone_release (
    phone       text        NOT NULL,
    account_id  uuid        NOT NULL REFERENCES account (id),
    released_at timestamptz NOT NULL
);

CREATE INDEX phone_release_phone_idx ON phone_release (phone, released_at DESC);
