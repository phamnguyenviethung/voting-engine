-- +goose Up
-- ADR-0016. A frozen ranking is what the public sees during the last ranking_freeze_seconds of a campaign: the ledger
-- as it stood at frozen_at, computed once after the closing barrier of frozen_at. Keyed by frozen_at, because
-- extending ends_at moves the freeze and needs a new computation. Append-only like the final tally.
CREATE TABLE voting.frozen_ranking_run (
    campaign_id uuid        NOT NULL,
    frozen_at   timestamptz NOT NULL,
    computed_at timestamptz NOT NULL,
    PRIMARY KEY (campaign_id, frozen_at)
);

CREATE TABLE voting.frozen_ranking (
    campaign_id  uuid        NOT NULL,
    frozen_at    timestamptz NOT NULL,
    candidate_id uuid        NOT NULL,
    rank         bigint      NOT NULL,
    points       bigint      NOT NULL,
    vote_count   bigint      NOT NULL,
    PRIMARY KEY (campaign_id, frozen_at, candidate_id),
    FOREIGN KEY (campaign_id, frozen_at) REFERENCES voting.frozen_ranking_run (campaign_id, frozen_at)
);

CREATE TRIGGER frozen_ranking_run_append_only BEFORE UPDATE OR DELETE ON voting.frozen_ranking_run
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();
CREATE TRIGGER frozen_ranking_append_only BEFORE UPDATE OR DELETE ON voting.frozen_ranking
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();

-- Auditors read why a vote was invalidated. Earlier invalidations carried the reason only in their event.
ALTER TABLE voting.vote_ledger_entry ADD COLUMN reason text;
ALTER TABLE voting.vote_ledger_entry ADD CONSTRAINT vote_ledger_entry_reason_only_for_invalidations
    CHECK (reason IS NULL OR entry_type = 'VOTE_INVALIDATED');
CREATE INDEX vote_ledger_invalidations_idx ON voting.vote_ledger_entry (campaign_id, entry_id) WHERE entry_type = 'VOTE_INVALIDATED';

-- +goose Down
DROP INDEX voting.vote_ledger_invalidations_idx;
ALTER TABLE voting.vote_ledger_entry DROP CONSTRAINT vote_ledger_entry_reason_only_for_invalidations;
ALTER TABLE voting.vote_ledger_entry DROP COLUMN reason;
DROP TABLE voting.frozen_ranking;
DROP TABLE voting.frozen_ranking_run;
