-- Campaign & Rules context (owned by campaign-service). See docs/architecture.md §5.4.

CREATE TABLE campaign (
    campaign_id                         uuid        PRIMARY KEY,
    name                                text        NOT NULL,
    status                              text        NOT NULL CHECK (status IN (
                                            'DRAFT', 'SCHEDULED', 'ACTIVE', 'PAUSED', 'ENDED',
                                            'FINALIZING', 'FINALIZED', 'CANCELLED')),
    starts_at                           timestamptz NOT NULL,
    ends_at                             timestamptz NOT NULL,
    timezone                            text        NOT NULL,
    snapshot_version                    bigint      NOT NULL CHECK (snapshot_version > 0),
    rule_set_version                    integer     NOT NULL CHECK (rule_set_version > 0),
    free_votes_per_period               integer     NOT NULL,
    free_votes_per_candidate_per_period integer,
    quota_period                        text        NOT NULL,
    max_votes_per_request               integer     NOT NULL,
    free_vote_points                    integer     NOT NULL,
    paid_vote_price                     integer     NOT NULL,
    paid_vote_points                    integer     NOT NULL,
    paid_votes_per_period               integer,
    final_tally_version                 integer,
    final_tally_checksum                text,
    version                             bigint      NOT NULL,
    created_at                          timestamptz NOT NULL,
    updated_at                          timestamptz NOT NULL,
    CHECK (ends_at > starts_at)
);

-- Scheduler scans for due transitions.
CREATE INDEX campaign_due_idx ON campaign (status, starts_at, ends_at)
    WHERE status IN ('SCHEDULED', 'ACTIVE', 'PAUSED', 'ENDED');

CREATE TABLE candidate (
    candidate_id uuid    PRIMARY KEY,
    campaign_id  uuid    NOT NULL REFERENCES campaign (campaign_id),
    name         text    NOT NULL,
    status       text    NOT NULL CHECK (status IN ('ACTIVE', 'WITHDRAWN')),
    position     integer NOT NULL,
    UNIQUE (campaign_id, name)
);

-- Audit trail of lifecycle changes.
CREATE TABLE campaign_transition (
    id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    campaign_id uuid        NOT NULL REFERENCES campaign (campaign_id),
    from_status text,
    to_status   text        NOT NULL,
    reason      text        NOT NULL,
    actor       text        NOT NULL,
    occurred_at timestamptz NOT NULL
);

CREATE INDEX campaign_transition_campaign_idx ON campaign_transition (campaign_id, id);

-- Every rule set version ever active, for audit.
CREATE TABLE rule_set_history (
    campaign_id      uuid        NOT NULL REFERENCES campaign (campaign_id),
    rule_set_version integer     NOT NULL,
    rules            jsonb       NOT NULL,
    created_at       timestamptz NOT NULL,
    PRIMARY KEY (campaign_id, rule_set_version)
);

CREATE TABLE outbox_event (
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

CREATE INDEX outbox_event_unpublished_idx ON outbox_event (id) WHERE published_at IS NULL;
