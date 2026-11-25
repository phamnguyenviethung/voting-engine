-- +goose Up
-- Integrity review (ADR-0017), owned by voting-service in its own schema. The signals are pseudonymous (a keyed hash
-- of the client network, a user-agent family) and are purged after a retention period; cases are kept as the audit
-- trail of every review decision.

CREATE TABLE integrity.vote_signal (
    vote_id            uuid        PRIMARY KEY,
    campaign_id        uuid        NOT NULL,
    candidate_id       uuid        NOT NULL,
    actor_id           text        NOT NULL,
    actor_type         text        NOT NULL,
    account_created_at timestamptz,
    vote_type          text        NOT NULL,
    vote_count         integer     NOT NULL,
    points             integer     NOT NULL,
    accepted_at        timestamptz NOT NULL,
    network_key        text        NOT NULL DEFAULT '',
    user_agent_family  text        NOT NULL,
    recorded_at        timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX vote_signal_campaign_idx ON integrity.vote_signal (campaign_id, accepted_at);
CREATE INDEX vote_signal_actor_idx ON integrity.vote_signal (campaign_id, actor_id, accepted_at);

CREATE TABLE integrity.review_case (
    case_id           uuid        PRIMARY KEY,
    campaign_id       uuid        NOT NULL,
    rule              text        NOT NULL,
    subject_key       text        NOT NULL,
    score             integer     NOT NULL CHECK (score BETWEEN 0 AND 100),
    evidence          jsonb       NOT NULL,
    status            text        NOT NULL CHECK (status IN ('OPEN', 'CONFIRMED', 'DISMISSED')),
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL,
    decided_by        text,
    decision_reason   text,
    decided_at        timestamptz,
    invalidated_votes integer     NOT NULL DEFAULT 0,
    UNIQUE (campaign_id, rule, subject_key),
    CHECK ((status = 'OPEN') = (decided_at IS NULL))
);

CREATE INDEX review_case_queue_idx ON integrity.review_case (campaign_id, status, score DESC);

-- Actors whose votes a confirmation invalidates. Only grows while the case is OPEN.
CREATE TABLE integrity.review_case_member (
    case_id  uuid NOT NULL REFERENCES integrity.review_case (case_id),
    actor_id text NOT NULL,
    PRIMARY KEY (case_id, actor_id)
);

-- +goose Down
DROP TABLE integrity.review_case_member;
DROP TABLE integrity.review_case;
DROP TABLE integrity.vote_signal;
