-- +goose Up
-- Names for the public pages: the ranking answers with the campaign and candidate names instead of bare ids.
-- campaign-service has always put them in the snapshot; Voting Core now keeps them. Rows written before this
-- migration have no name until the next snapshot version of their campaign arrives.
ALTER TABLE voting.campaign_snapshot  ADD COLUMN name text;
ALTER TABLE voting.candidate_snapshot ADD COLUMN name text;

-- +goose Down
ALTER TABLE voting.candidate_snapshot DROP COLUMN name;
ALTER TABLE voting.campaign_snapshot  DROP COLUMN name;
