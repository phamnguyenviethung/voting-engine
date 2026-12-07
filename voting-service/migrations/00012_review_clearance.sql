-- +goose Up
-- Certification waits for the integrity review: once the review period has passed and no review case blocks the
-- latest final tally version, voting-service records a clearance and announces it to campaign-service.

-- When Voting Core first saw the campaign FINALIZED. That is never before campaign-service's finalized_at, so a
-- review period measured from here has also passed there.
ALTER TABLE voting.campaign_snapshot ADD COLUMN finalized_seen_at timestamptz;

-- Campaigns finalized before this change: their first final tally is the closest record of that moment.
UPDATE voting.campaign_snapshot s
   SET finalized_seen_at = coalesce(
       (SELECT min(r.computed_at) FROM voting.final_tally_run r WHERE r.campaign_id = s.campaign_id), s.updated_at)
 WHERE s.status = 'FINALIZED';

CREATE TABLE voting.review_clearance (
    campaign_id   uuid        NOT NULL,
    tally_version integer     NOT NULL,
    cleared_at    timestamptz NOT NULL,
    PRIMARY KEY (campaign_id, tally_version),
    FOREIGN KEY (campaign_id, tally_version) REFERENCES voting.final_tally_run (campaign_id, tally_version)
);

CREATE TRIGGER review_clearance_append_only BEFORE UPDATE OR DELETE ON voting.review_clearance
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();

-- +goose Down
DROP TABLE voting.review_clearance;
ALTER TABLE voting.campaign_snapshot DROP COLUMN finalized_seen_at;
