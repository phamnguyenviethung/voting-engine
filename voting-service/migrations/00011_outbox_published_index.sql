-- +goose Up
-- ADR-0007: published outbox rows are deleted after a retention period; this index lets the cleanup find the old ones
-- without scanning the table. Only the relay (never a vote transaction) pays for it, when it marks a row published.
CREATE INDEX outbox_event_published_idx ON voting.outbox_event (published_at) WHERE published_at IS NOT NULL;

-- +goose Down
DROP INDEX voting.outbox_event_published_idx;
