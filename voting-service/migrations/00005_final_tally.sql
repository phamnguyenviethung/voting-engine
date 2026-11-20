-- +goose Up
-- Final rankings (ADR-0008): computed from the ledger, versioned, never overwritten.

CREATE TABLE voting.final_tally_run (
    campaign_id      uuid        NOT NULL,
    tally_version    integer     NOT NULL CHECK (tally_version > 0),
    ledger_watermark bigint      NOT NULL,  -- highest ledger entry included
    entry_count      bigint      NOT NULL,
    checksum         text        NOT NULL,
    reason           text        NOT NULL,
    computed_at      timestamptz NOT NULL,
    PRIMARY KEY (campaign_id, tally_version)
);

CREATE TABLE voting.final_tally (
    campaign_id   uuid    NOT NULL,
    tally_version integer NOT NULL,
    candidate_id  uuid    NOT NULL,
    rank          bigint  NOT NULL,
    points        bigint  NOT NULL,
    vote_count    bigint  NOT NULL,
    PRIMARY KEY (campaign_id, tally_version, candidate_id),
    FOREIGN KEY (campaign_id, tally_version) REFERENCES voting.final_tally_run (campaign_id, tally_version)
);

CREATE TRIGGER final_tally_run_append_only BEFORE UPDATE OR DELETE ON voting.final_tally_run
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();
CREATE TRIGGER final_tally_append_only BEFORE UPDATE OR DELETE ON voting.final_tally
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();

-- +goose Down
DROP TABLE voting.final_tally;
DROP TABLE voting.final_tally_run;
