-- +goose Up
-- ADR-0018: the autonomous system of the client and whether it belongs to a hosting provider (0 / false: unknown).
ALTER TABLE integrity.vote_signal
    ADD COLUMN asn             bigint  NOT NULL DEFAULT 0,
    ADD COLUMN hosting_network boolean NOT NULL DEFAULT false;
CREATE INDEX vote_signal_hosting_idx ON integrity.vote_signal (campaign_id, asn) WHERE hosting_network;

-- +goose Down
DROP INDEX integrity.vote_signal_hosting_idx;
ALTER TABLE integrity.vote_signal DROP COLUMN hosting_network, DROP COLUMN asn;
