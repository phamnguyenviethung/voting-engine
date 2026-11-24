-- Identity context (owned by identity-service). See ADR-0010. PII (the email) lives only here.

CREATE TABLE account (
    id            uuid        PRIMARY KEY,
    email         text        NOT NULL UNIQUE,            -- stored lower-case
    password_hash text        NOT NULL,
    identity_level text       NOT NULL CHECK (identity_level IN ('ACCOUNT', 'VERIFIED_ACCOUNT')),
    roles         text        NOT NULL DEFAULT '',        -- comma separated; currently only ADMIN
    created_at    timestamptz NOT NULL,
    updated_at    timestamptz NOT NULL
);

-- A guest is just an opaque id; there is nothing personal to store.
CREATE TABLE guest (
    id           text        PRIMARY KEY,
    created_at   timestamptz NOT NULL,
    last_seen_at timestamptz NOT NULL
);

-- Only the hash of a refresh token is stored. A token is used once; replaying a used token revokes its family.
CREATE TABLE refresh_token (
    token_hash text        PRIMARY KEY,
    family_id  uuid        NOT NULL,
    account_id uuid        NOT NULL REFERENCES account (id),
    expires_at timestamptz NOT NULL,
    used_at    timestamptz,
    revoked_at timestamptz,
    created_at timestamptz NOT NULL
);

CREATE INDEX refresh_token_family_idx ON refresh_token (family_id);

-- Signing keys. Private keys are stored in the database for development; a deployment would keep
-- them in a KMS/HSM (ADR-0010).
CREATE TABLE signing_key (
    kid         text        PRIMARY KEY,
    private_key text        NOT NULL,
    public_key  text        NOT NULL,
    status      text        NOT NULL CHECK (status IN ('ACTIVE', 'RETIRED')),
    created_at  timestamptz NOT NULL,
    valid_until timestamptz                                 -- set when retired: end of the JWKS overlap
);

CREATE UNIQUE INDEX signing_key_one_active ON signing_key ((true)) WHERE status = 'ACTIVE';
