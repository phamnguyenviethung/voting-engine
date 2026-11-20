-- Credit context (owned by credit-service). Payment is out of scope: a GRANT records a
-- confirmed payment. See docs/architecture.md §5.6 and ADR-0006.

CREATE TABLE credit_account (
    account_id text        PRIMARY KEY,
    available  bigint      NOT NULL CHECK (available >= 0),
    reserved   bigint      NOT NULL CHECK (reserved >= 0),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);

-- No foreign key to credit_account: the reservation row is inserted first so concurrent
-- requests with the same key serialize on its unique index before any balance changes.
CREATE TABLE credit_reservation (
    reservation_id  uuid        PRIMARY KEY,
    reservation_key uuid        NOT NULL UNIQUE,   -- Voting Core attempt_id
    account_id      text        NOT NULL,
    amount          bigint      NOT NULL CHECK (amount > 0),
    state           text        NOT NULL CHECK (state IN ('RESERVED', 'CAPTURED', 'RELEASED')),
    expires_at      timestamptz NOT NULL,
    next_check_at   timestamptz NOT NULL,
    resolution      text,
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL
);

CREATE INDEX credit_reservation_due_idx ON credit_reservation (next_check_at) WHERE state = 'RESERVED';

-- Every balance change. (entry_type, reference) is unique, which makes each operation
-- idempotent: one GRANT per payment, one RESERVE/CAPTURE/RELEASE per reservation.
CREATE TABLE credit_ledger_entry (
    entry_id        bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id      text        NOT NULL,
    entry_type      text        NOT NULL CHECK (entry_type IN ('GRANT', 'RESERVE', 'CAPTURE', 'RELEASE')),
    available_delta bigint      NOT NULL,
    reserved_delta  bigint      NOT NULL,
    reference       text        NOT NULL,
    created_at      timestamptz NOT NULL,
    UNIQUE (entry_type, reference)
);

CREATE INDEX credit_ledger_account_idx ON credit_ledger_entry (account_id, entry_id);

CREATE FUNCTION forbid_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'table %.% is append-only (% is not allowed)', TG_TABLE_SCHEMA, TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER credit_ledger_append_only BEFORE UPDATE OR DELETE ON credit_ledger_entry
    FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER credit_ledger_no_truncate BEFORE TRUNCATE ON credit_ledger_entry
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();
