-- +goose Up
-- Voting Core schema (Phase 1: free votes). See docs/architecture.md §5.

-- The voting schema itself is created by deploy/postgres/init or postgres.Migrate.

-- Read model of campaigns owned by campaign-service. Seeded by an internal endpoint until the
-- Kafka consumer exists (Phase 3). Only newer snapshot versions are applied.
CREATE TABLE voting.campaign_snapshot (
    campaign_id      uuid        PRIMARY KEY,
    status           text        NOT NULL CHECK (status IN (
                         'DRAFT', 'SCHEDULED', 'ACTIVE', 'PAUSED', 'ENDED',
                         'FINALIZING', 'FINALIZED', 'CANCELLED')),
    starts_at        timestamptz NOT NULL,
    ends_at          timestamptz NOT NULL,
    timezone         text        NOT NULL,
    snapshot_version bigint      NOT NULL CHECK (snapshot_version > 0),
    rule_set_version integer     NOT NULL CHECK (rule_set_version > 0),
    rules            jsonb       NOT NULL,
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CHECK (ends_at > starts_at)
);

CREATE TABLE voting.candidate_snapshot (
    campaign_id  uuid NOT NULL REFERENCES voting.campaign_snapshot (campaign_id) ON DELETE CASCADE,
    candidate_id uuid NOT NULL,
    status       text NOT NULL CHECK (status IN ('ACTIVE', 'WITHDRAWN')),
    PRIMARY KEY (campaign_id, candidate_id)
);

-- One row per accepted voting action. Append-only: never updated or deleted.
CREATE TABLE voting.vote (
    vote_id                   uuid        PRIMARY KEY,
    campaign_id               uuid        NOT NULL,
    candidate_id              uuid        NOT NULL,
    actor_id                  text        NOT NULL,
    vote_type                 text        NOT NULL CHECK (vote_type IN ('FREE', 'PAID')),
    vote_count                integer     NOT NULL CHECK (vote_count > 0),
    points                    integer     NOT NULL CHECK (points > 0),
    accepted_at               timestamptz NOT NULL,
    idempotency_key           text        NOT NULL,
    campaign_snapshot_version bigint      NOT NULL,
    rule_set_version          integer     NOT NULL
);

CREATE INDEX vote_actor_history_idx ON voting.vote (actor_id, accepted_at DESC, vote_id DESC);
CREATE INDEX vote_campaign_candidate_idx ON voting.vote (campaign_id, candidate_id);

-- Point changes per candidate. Corrections append negative entries (Phase 4).
CREATE TABLE voting.vote_ledger_entry (
    entry_id     bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    vote_id      uuid        NOT NULL REFERENCES voting.vote (vote_id),
    campaign_id  uuid        NOT NULL,
    candidate_id uuid        NOT NULL,
    entry_type   text        NOT NULL CHECK (entry_type IN ('VOTE_ACCEPTED', 'VOTE_INVALIDATED')),
    points_delta integer     NOT NULL CHECK (points_delta <> 0),
    created_at   timestamptz NOT NULL,
    UNIQUE (vote_id, entry_type)
);

CREATE INDEX vote_ledger_campaign_idx ON voting.vote_ledger_entry (campaign_id, candidate_id);

-- Quota counters. scope_key encodes scope type and identifiers; period_start is the start of
-- the quota period in the campaign timezone (or the campaign start for whole-campaign quotas).
CREATE TABLE voting.vote_quota_usage (
    scope_key    text        NOT NULL,
    period_start timestamptz NOT NULL,
    scope_type   text        NOT NULL,
    campaign_id  uuid        NOT NULL,
    actor_id     text        NOT NULL,
    used         integer     NOT NULL CHECK (used >= 0),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (scope_key, period_start)
);

-- Idempotency records are committed atomically with the vote. A key identifies one attempt
-- whose outcome (accepted or business-rejected) is final.
CREATE TABLE voting.idempotency_record (
    actor_id            text        NOT NULL,
    campaign_id         uuid        NOT NULL,
    operation           text        NOT NULL,
    idempotency_key     text        NOT NULL,
    request_fingerprint bytea       NOT NULL,
    status              text        NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    outcome             text        CHECK (outcome IN ('ACCEPTED', 'REJECTED')),
    rejection_code      text,
    vote_id             uuid        REFERENCES voting.vote (vote_id),
    created_at          timestamptz NOT NULL,
    expires_at          timestamptz NOT NULL,
    PRIMARY KEY (actor_id, campaign_id, operation, idempotency_key),
    CHECK (status = 'IN_PROGRESS' OR outcome IS NOT NULL),
    CHECK (outcome IS DISTINCT FROM 'ACCEPTED' OR vote_id IS NOT NULL),
    CHECK (outcome IS DISTINCT FROM 'REJECTED' OR rejection_code IS NOT NULL)
);

CREATE INDEX idempotency_record_expires_idx ON voting.idempotency_record (expires_at);

-- Transactional outbox (relay added in Phase 2).
CREATE TABLE voting.outbox_event (
    id             bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id       uuid        NOT NULL UNIQUE,
    event_type     text        NOT NULL,
    schema_version integer     NOT NULL,
    aggregate_type text        NOT NULL,
    aggregate_id   text        NOT NULL,
    partition_key  text        NOT NULL,
    payload        jsonb       NOT NULL,
    occurred_at    timestamptz NOT NULL,
    published_at   timestamptz
);

CREATE INDEX outbox_event_unpublished_idx ON voting.outbox_event (id) WHERE published_at IS NULL;

-- +goose Down
DROP TABLE voting.outbox_event;
DROP TABLE voting.idempotency_record;
DROP TABLE voting.vote_quota_usage;
DROP TABLE voting.vote_ledger_entry;
DROP TABLE voting.vote;
DROP TABLE voting.candidate_snapshot;
DROP TABLE voting.campaign_snapshot;
