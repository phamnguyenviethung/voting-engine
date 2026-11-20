-- +goose Up
-- Paid votes: saga state for RESERVE → COMMIT VOTE → CAPTURE (ADR-0006).

CREATE TABLE voting.vote_attempt (
    attempt_id      uuid        PRIMARY KEY,  -- also the credit reservation_key
    actor_id        text        NOT NULL,
    campaign_id     uuid        NOT NULL,
    candidate_id    uuid        NOT NULL,
    vote_count      integer     NOT NULL CHECK (vote_count > 0),
    credit_amount   bigint      NOT NULL CHECK (credit_amount > 0),
    idempotency_key text        NOT NULL,
    state           text        NOT NULL CHECK (state IN (
                        'PENDING_RESERVATION', 'RESERVED', 'ACCEPTED', 'REJECTED', 'ABANDONED')),
    reservation_id  uuid,
    rejection_code  text,
    vote_id         uuid        REFERENCES voting.vote (vote_id),
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    CHECK (state <> 'ACCEPTED' OR (vote_id IS NOT NULL AND reservation_id IS NOT NULL)),
    CHECK (state NOT IN ('REJECTED', 'ABANDONED') OR rejection_code IS NOT NULL)
);

CREATE INDEX vote_attempt_pending_idx ON voting.vote_attempt (created_at)
    WHERE state IN ('PENDING_RESERVATION', 'RESERVED');

ALTER TABLE voting.vote ADD COLUMN attempt_id uuid;
ALTER TABLE voting.vote ADD COLUMN credit_reservation_id uuid;
ALTER TABLE voting.vote ADD CONSTRAINT vote_paid_has_reservation
    CHECK (vote_type <> 'PAID' OR (attempt_id IS NOT NULL AND credit_reservation_id IS NOT NULL));

-- PENDING: a paid attempt exists and its outcome is not decided yet; retries resume it.
ALTER TABLE voting.idempotency_record ADD COLUMN attempt_id uuid;
ALTER TABLE voting.idempotency_record DROP CONSTRAINT idempotency_record_status_check;
ALTER TABLE voting.idempotency_record ADD CONSTRAINT idempotency_record_status_check
    CHECK (status IN ('IN_PROGRESS', 'PENDING', 'COMPLETED'));
ALTER TABLE voting.idempotency_record ADD CONSTRAINT idempotency_record_pending_has_attempt
    CHECK (status <> 'PENDING' OR attempt_id IS NOT NULL);
ALTER TABLE voting.idempotency_record DROP CONSTRAINT idempotency_record_check;
ALTER TABLE voting.idempotency_record ADD CONSTRAINT idempotency_record_completed_has_outcome
    CHECK (status <> 'COMPLETED' OR outcome IS NOT NULL);

-- +goose Down
ALTER TABLE voting.idempotency_record DROP CONSTRAINT idempotency_record_completed_has_outcome;
ALTER TABLE voting.idempotency_record ADD CONSTRAINT idempotency_record_check
    CHECK (status = 'IN_PROGRESS' OR outcome IS NOT NULL);
ALTER TABLE voting.idempotency_record DROP CONSTRAINT idempotency_record_pending_has_attempt;
ALTER TABLE voting.idempotency_record DROP CONSTRAINT idempotency_record_status_check;
ALTER TABLE voting.idempotency_record ADD CONSTRAINT idempotency_record_status_check
    CHECK (status IN ('IN_PROGRESS', 'COMPLETED'));
ALTER TABLE voting.idempotency_record DROP COLUMN attempt_id;
ALTER TABLE voting.vote DROP CONSTRAINT vote_paid_has_reservation;
ALTER TABLE voting.vote DROP COLUMN credit_reservation_id;
ALTER TABLE voting.vote DROP COLUMN attempt_id;
DROP TABLE voting.vote_attempt;
