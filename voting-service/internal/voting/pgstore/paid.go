package pgstore

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/voting"
)

// Persistence of paid vote attempts (voting.vote_attempt), the saga state of the paid vote.

const attemptColumns = `attempt_id, actor_id, campaign_id, candidate_id, vote_count, idempotency_key, state,
	credit_amount, reservation_id, rejection_code, vote_id, created_at`

func scanAttempt(row pgx.Row) (voting.Attempt, error) {
	var a voting.Attempt
	var state string
	var rejection *string
	err := row.Scan(&a.ID, &a.ActorID, &a.CampaignID, &a.CandidateID, &a.VoteCount, &a.IdempotencyKey, &state,
		&a.Amount, &a.ReservationID, &rejection, &a.VoteID, &a.CreatedAt)
	a.State = voting.AttemptState(state)
	if rejection != nil {
		c := voting.RejectionCode(*rejection)
		a.Rejection = &c
	}
	return a, err
}

func (r txRepo) CreateAttempt(ctx context.Context, a voting.Attempt) error {
	if _, err := r.tx.Exec(ctx, `
		INSERT INTO voting.vote_attempt
		    (attempt_id, actor_id, campaign_id, candidate_id, vote_count, credit_amount, idempotency_key,
		     state, created_at, updated_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $9)`,
		a.ID, a.ActorID, a.CampaignID, a.CandidateID, a.VoteCount, a.Amount, a.IdempotencyKey,
		string(a.State), a.CreatedAt); err != nil {
		return fmt.Errorf("insert attempt: %w", err)
	}
	return nil
}

func (r txRepo) GetAttempt(ctx context.Context, id uuid.UUID) (voting.Attempt, error) {
	return scanAttempt(r.tx.QueryRow(ctx, `SELECT `+attemptColumns+` FROM voting.vote_attempt WHERE attempt_id = $1`, id))
}

func (r txRepo) LockAttempt(ctx context.Context, id uuid.UUID) (voting.Attempt, error) {
	a, err := scanAttempt(r.tx.QueryRow(ctx, `SELECT `+attemptColumns+` FROM voting.vote_attempt WHERE attempt_id = $1 FOR UPDATE`, id))
	if errors.Is(err, pgx.ErrNoRows) {
		return a, fmt.Errorf("lock attempt %s: %w", id, voting.ErrAttemptNotFound)
	}
	if err != nil {
		return a, fmt.Errorf("lock attempt %s: %w", id, err)
	}
	return a, nil
}

func (r txRepo) LockStaleAttempts(ctx context.Context, cutoff time.Time, limit int) ([]voting.Attempt, error) {
	rows, err := r.tx.Query(ctx, `
		SELECT `+attemptColumns+` FROM voting.vote_attempt
		 WHERE state IN ('PENDING_RESERVATION', 'RESERVED') AND created_at < $1
		 ORDER BY created_at
		 LIMIT $2
		   FOR UPDATE SKIP LOCKED`, cutoff, limit)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(row pgx.CollectableRow) (voting.Attempt, error) { return scanAttempt(row) })
}

func (r txRepo) MarkAttemptReserved(ctx context.Context, id, reservationID uuid.UUID, now time.Time) error {
	if _, err := r.tx.Exec(ctx, `UPDATE voting.vote_attempt SET state = 'RESERVED', reservation_id = $2, updated_at = $3 WHERE attempt_id = $1`,
		id, reservationID, now); err != nil {
		return fmt.Errorf("mark attempt reserved: %w", err)
	}
	return nil
}

func (r txRepo) MarkAttemptAccepted(ctx context.Context, id, voteID uuid.UUID, now time.Time) error {
	if _, err := r.tx.Exec(ctx, `UPDATE voting.vote_attempt SET state = 'ACCEPTED', vote_id = $2, updated_at = $3 WHERE attempt_id = $1`,
		id, voteID, now); err != nil {
		return fmt.Errorf("mark attempt accepted: %w", err)
	}
	return nil
}

func (r txRepo) FinishAttempt(ctx context.Context, id uuid.UUID, state voting.AttemptState, code voting.RejectionCode, now time.Time) error {
	if _, err := r.tx.Exec(ctx, `
		UPDATE voting.vote_attempt SET state = $2, rejection_code = $3, updated_at = $4
		 WHERE attempt_id = $1 AND state IN ('PENDING_RESERVATION', 'RESERVED')`,
		id, string(state), string(code), now); err != nil {
		return fmt.Errorf("finish attempt: %w", err)
	}
	return nil
}
