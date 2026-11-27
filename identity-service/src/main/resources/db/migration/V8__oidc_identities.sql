-- Passwordless OIDC accounts, external identity bindings, and single-use OIDC PKCE/state/nonce records.

ALTER TABLE account ALTER COLUMN password_hash DROP NOT NULL;

CREATE TABLE external_identity (
    provider         text        NOT NULL CHECK (provider IN ('GOOGLE')),
    provider_subject text        NOT NULL,
    account_id       uuid        NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    email            text        NOT NULL,
    created_at       timestamptz NOT NULL,
    last_login_at    timestamptz NOT NULL,
    PRIMARY KEY (provider, provider_subject),
    UNIQUE (account_id, provider)
);

CREATE INDEX external_identity_account_idx ON external_identity (account_id);

CREATE TABLE oidc_auth_state (
    state_hash    text        PRIMARY KEY,
    provider      text        NOT NULL CHECK (provider IN ('GOOGLE')),
    nonce         text        NOT NULL,
    code_verifier text        NOT NULL,
    redirect_uri  text        NOT NULL,
    expires_at    timestamptz NOT NULL,
    consumed_at   timestamptz,
    created_at    timestamptz NOT NULL
);

CREATE INDEX oidc_auth_state_expires_idx ON oidc_auth_state (expires_at);
