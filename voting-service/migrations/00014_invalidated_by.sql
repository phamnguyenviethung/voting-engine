-- +goose Up
-- Who invalidated a vote (account id of the administrator), for auditors. Kept apart from the reason, which the public
-- final ranking repeats. Null for invalidations recorded before this migration.
ALTER TABLE voting.vote_ledger_entry ADD COLUMN invalidated_by text;
ALTER TABLE voting.vote_ledger_entry ADD CONSTRAINT vote_ledger_entry_invalidated_by_only_for_invalidations
    CHECK (invalidated_by IS NULL OR entry_type = 'VOTE_INVALIDATED');

-- +goose Down
ALTER TABLE voting.vote_ledger_entry DROP CONSTRAINT vote_ledger_entry_invalidated_by_only_for_invalidations;
ALTER TABLE voting.vote_ledger_entry DROP COLUMN invalidated_by;
