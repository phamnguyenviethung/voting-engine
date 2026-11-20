-- +goose Up
-- Votes and ledger entries are audit records: corrections append new ledger entries instead
-- of modifying history (docs/architecture.md §5.7). Enforce this in the database so a bug or
-- an ad-hoc query cannot silently rewrite history. A superuser can still disable triggers
-- explicitly, which is itself an auditable action.

-- +goose StatementBegin
CREATE FUNCTION voting.forbid_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'table %.% is append-only (% is not allowed)', TG_TABLE_SCHEMA, TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$;
-- +goose StatementEnd

CREATE TRIGGER vote_append_only
    BEFORE UPDATE OR DELETE ON voting.vote
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();
CREATE TRIGGER vote_no_truncate
    BEFORE TRUNCATE ON voting.vote
    FOR EACH STATEMENT EXECUTE FUNCTION voting.forbid_mutation();

CREATE TRIGGER vote_ledger_append_only
    BEFORE UPDATE OR DELETE ON voting.vote_ledger_entry
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();
CREATE TRIGGER vote_ledger_no_truncate
    BEFORE TRUNCATE ON voting.vote_ledger_entry
    FOR EACH STATEMENT EXECUTE FUNCTION voting.forbid_mutation();

-- +goose Down
DROP TRIGGER vote_ledger_no_truncate ON voting.vote_ledger_entry;
DROP TRIGGER vote_ledger_append_only ON voting.vote_ledger_entry;
DROP TRIGGER vote_no_truncate ON voting.vote;
DROP TRIGGER vote_append_only ON voting.vote;
DROP FUNCTION voting.forbid_mutation();
