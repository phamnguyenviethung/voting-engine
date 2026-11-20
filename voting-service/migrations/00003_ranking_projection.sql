-- +goose Up
-- Live ranking projection (ADR-0008). Derived data: it can be truncated and rebuilt from
-- voting.vote_ledger_entry at any time. The ranking schema is created by postgres.Migrate.

CREATE TABLE ranking.candidate_tally (
    campaign_id     uuid        NOT NULL,
    candidate_id    uuid        NOT NULL,
    points          bigint      NOT NULL,
    vote_count      bigint      NOT NULL,
    entries_applied bigint      NOT NULL,
    updated_at      timestamptz NOT NULL,
    PRIMARY KEY (campaign_id, candidate_id)
);

CREATE INDEX candidate_tally_rank_idx ON ranking.candidate_tally (campaign_id, points DESC, candidate_id);

-- Deduplication keyed on the ledger entry (the identity of the fact), not on the message:
-- a re-published or replayed event carrying an already applied entry is ignored.
CREATE TABLE ranking.applied_ledger_entry (
    entry_id    bigint      PRIMARY KEY,
    campaign_id uuid        NOT NULL,
    applied_at  timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX applied_ledger_entry_campaign_idx ON ranking.applied_ledger_entry (campaign_id);

-- +goose Down
DROP TABLE ranking.applied_ledger_entry;
DROP TABLE ranking.candidate_tally;
