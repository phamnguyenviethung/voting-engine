-- +goose Up
-- ADR-0017: CERTIFIED follows FINALIZED once a campaign's review period has passed.
ALTER TABLE voting.campaign_snapshot DROP CONSTRAINT campaign_snapshot_status_check;
ALTER TABLE voting.campaign_snapshot ADD CONSTRAINT campaign_snapshot_status_check CHECK (status IN (
    'DRAFT', 'SCHEDULED', 'ACTIVE', 'PAUSED', 'ENDED', 'FINALIZING', 'FINALIZED', 'CERTIFIED', 'CANCELLED'));

-- +goose Down
ALTER TABLE voting.campaign_snapshot DROP CONSTRAINT campaign_snapshot_status_check;
ALTER TABLE voting.campaign_snapshot ADD CONSTRAINT campaign_snapshot_status_check CHECK (status IN (
    'DRAFT', 'SCHEDULED', 'ACTIVE', 'PAUSED', 'ENDED', 'FINALIZING', 'FINALIZED', 'CANCELLED'));
