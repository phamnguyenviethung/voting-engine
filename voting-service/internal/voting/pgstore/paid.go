package pgstore

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
)

// Paid vote saga (ADR-0006):
//
//	Txn A  claim idempotency key, evaluate rules, create attempt PENDING_RESERVATION
//	HTTP   reserve credit (idempotent by reservation_key = attempt_id), outside any transaction
//	Txn B  lock attempt, re-evaluate rules and quota, accept (VoteAccepted → capture) or
//	       reject (CreditReleaseRequested → release)
//
// A crash or timeout anywhere leaves the attempt pending: a client retry with the same key
// resumes it, and the sweeper or the resolution endpoint eventually abandons it. ABANDONED is
// terminal, so a release can never race with a late acceptance.

type attempt struct {
	id            uuid.UUID
	actorID       string
	campaignID    uuid.UUID
	key           string
	state         voting.AttemptState
	amount        int64
	reservationID *uuid.UUID
	rejection     *string
	voteID        *uuid.UUID
	createdAt     time.Time
}

const attemptColumns = `attempt_id, actor_id, campaign_id, idempotency_key, state, credit_amount,
	reservation_id, rejection_code, vote_id, created_at`

func scanAttempt(row pgx.Row) (attempt, error) {
	var a attempt
	var state string
	err := row.Scan(&a.id, &a.actorID, &a.campaignID, &a.key, &state, &a.amount, &a.reservationID,
		&a.rejection, &a.voteID, &a.createdAt)
	a.state = voting.AttemptState(state)
	return a, err
}

func lockAttempt(ctx context.Context, tx pgx.Tx, id uuid.UUID) (attempt, error) {
	a, err := scanAttempt(tx.QueryRow(ctx, `SELECT `+attemptColumns+` FROM voting.vote_attempt WHERE attempt_id = $1 FOR UPDATE`, id))
	if err != nil {
		return a, fmt.Errorf("lock attempt %s: %w", id, err)
	}
	return a, nil
}

// settledResult converts a decided attempt into the result a retry receives.
func settledResult(ctx context.Context, tx pgx.Tx, a attempt) (voting.CastResult, error) {
	switch a.state {
	case voting.AttemptAccepted:
		v, err := loadVote(ctx, tx, *a.voteID)
		if err != nil {
			return voting.CastResult{}, err
		}
		return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &v, Replayed: true}, nil
	case voting.AttemptRejected, voting.AttemptAbandoned:
		return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: voting.RejectionCode(*a.rejection), Replayed: true}, nil
	}
	return voting.CastResult{}, fmt.Errorf("attempt %s is still %s", a.id, a.state)
}

func (s *Store) castPaidVote(ctx context.Context, cmd voting.CastVoteCommand) (voting.CastResult, error) {
	if s.credit == nil {
		return voting.CastResult{}, voting.ErrPaidVotingUnavailable
	}

	// Txn A.
	var att attempt
	var done *voting.CastResult
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{IsoLevel: pgx.ReadCommitted}, func(tx pgx.Tx) error {
		now, err := txNow(ctx, tx)
		if err != nil {
			return err
		}
		claimed, err := s.claimIdempotencyKey(ctx, tx, cmd, now)
		if err != nil {
			return err
		}
		if !claimed {
			rec, err := readIdempotency(ctx, tx, cmd)
			if err != nil {
				return err
			}
			switch rec.status {
			case "COMPLETED":
				r, err := rec.replay(ctx, tx)
				done = &r
				return err
			case "PENDING": // resume the existing attempt
				att, err = scanAttempt(tx.QueryRow(ctx, `SELECT `+attemptColumns+` FROM voting.vote_attempt WHERE attempt_id = $1`, *rec.attemptID))
				return err
			}
			return fmt.Errorf("idempotency record in unexpected state %q", rec.status)
		}

		campaign, candidate, err := loadCampaignAndCandidate(ctx, tx, cmd.CampaignID, cmd.CandidateID)
		if err != nil {
			return err
		}
		decision, err := voting.Decide(campaign, candidate, cmd, now)
		if err != nil {
			return err
		}
		if decision.Rejection != "" {
			// Fail fast without touching credit; Txn B would reject it anyway.
			r, err := completeRejected(ctx, tx, cmd, decision.Rejection)
			done = &r
			return err
		}

		// The price is fixed when the attempt is created: it is the amount reserved and captured.
		att = attempt{id: uuid.Must(uuid.NewV7()), actorID: cmd.ActorID, campaignID: cmd.CampaignID,
			key: cmd.IdempotencyKey, state: voting.AttemptPendingReservation, amount: decision.CreditAmount, createdAt: now}
		if _, err := tx.Exec(ctx, `
			INSERT INTO voting.vote_attempt
			    (attempt_id, actor_id, campaign_id, candidate_id, vote_count, credit_amount, idempotency_key,
			     state, created_at, updated_at)
			VALUES ($1, $2, $3, $4, $5, $6, $7, 'PENDING_RESERVATION', $8, $8)`,
			att.id, cmd.ActorID, cmd.CampaignID, cmd.CandidateID, cmd.VoteCount, att.amount, cmd.IdempotencyKey, now); err != nil {
			return fmt.Errorf("insert attempt: %w", err)
		}
		if _, err := tx.Exec(ctx, `
			UPDATE voting.idempotency_record SET status = 'PENDING', attempt_id = $5
			 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
			cmd.ActorID, cmd.CampaignID, voting.OperationCastVote, cmd.IdempotencyKey, att.id); err != nil {
			return fmt.Errorf("mark idempotency pending: %w", err)
		}
		return nil
	})
	if err != nil {
		return voting.CastResult{}, err
	}
	if done != nil {
		return *done, nil
	}
	if !att.state.Pending() {
		// Resumed an attempt that was decided after its idempotency record was read.
		return s.settled(ctx, att.id)
	}

	// Reserve outside any transaction: no locks are held across the network call.
	res, err := s.credit.Reserve(ctx, voting.ReservationRequest{
		ReservationKey: att.id, AccountID: cmd.ActorID, Amount: att.amount, TTL: s.reservationTTL,
	})
	if errors.Is(err, voting.ErrInsufficientCredit) {
		return s.rejectWithoutReservation(ctx, cmd, att.id)
	}
	if err != nil {
		// Unknown outcome: the attempt stays pending; a retry with the same key resumes it.
		return voting.CastResult{}, fmt.Errorf("reserve credit: %w", err)
	}

	// Txn B.
	var result voting.CastResult
	err = pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{IsoLevel: pgx.ReadCommitted}, func(tx pgx.Tx) error {
		var err error
		result, err = s.commitPaidVote(ctx, tx, cmd, att.id, res)
		return err
	})
	if err != nil {
		return voting.CastResult{}, err
	}
	return result, nil
}

func (s *Store) settled(ctx context.Context, attemptID uuid.UUID) (voting.CastResult, error) {
	var result voting.CastResult
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		a, err := lockAttempt(ctx, tx, attemptID)
		if err != nil {
			return err
		}
		result, err = settledResult(ctx, tx, a)
		return err
	})
	return result, err
}

func (s *Store) commitPaidVote(ctx context.Context, tx pgx.Tx, cmd voting.CastVoteCommand, attemptID uuid.UUID, res voting.Reservation) (voting.CastResult, error) {
	now, err := txNow(ctx, tx)
	if err != nil {
		return voting.CastResult{}, err
	}
	// The row lock serializes concurrent resumes of the same attempt, the sweeper and the
	// resolution endpoint.
	att, err := lockAttempt(ctx, tx, attemptID)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !att.state.Pending() {
		return settledResult(ctx, tx, att)
	}
	if res.State != "RESERVED" {
		// A pending attempt can only have a live reservation; anything else is a bug elsewhere.
		return voting.CastResult{}, fmt.Errorf("attempt %s is pending but reservation %s is %s", att.id, res.ReservationID, res.State)
	}
	if _, err := tx.Exec(ctx, `UPDATE voting.vote_attempt SET state = 'RESERVED', reservation_id = $2, updated_at = $3 WHERE attempt_id = $1`,
		att.id, res.ReservationID, now); err != nil {
		return voting.CastResult{}, fmt.Errorf("mark attempt reserved: %w", err)
	}
	att.reservationID = &res.ReservationID

	campaign, candidate, err := loadCampaignAndCandidate(ctx, tx, cmd.CampaignID, cmd.CandidateID)
	if err != nil {
		return voting.CastResult{}, err
	}
	decision, err := voting.Decide(campaign, candidate, cmd, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if decision.Rejection != "" {
		return rejectAttempt(ctx, tx, att, decision.Rejection, now)
	}
	ok, err := claimQuotas(ctx, tx, cmd, decision.Claims, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !ok {
		return rejectAttempt(ctx, tx, att, voting.RejectQuotaExceeded, now)
	}

	vote := newVote(cmd, campaign, decision, now)
	vote.AttemptID, vote.CreditReservationID = &att.id, att.reservationID
	if err := insertAcceptedVote(ctx, tx, vote, att.amount); err != nil {
		return voting.CastResult{}, err
	}
	if _, err := tx.Exec(ctx, `UPDATE voting.vote_attempt SET state = 'ACCEPTED', vote_id = $2, updated_at = $3 WHERE attempt_id = $1`,
		att.id, vote.VoteID, now); err != nil {
		return voting.CastResult{}, fmt.Errorf("mark attempt accepted: %w", err)
	}
	if err := completeAccepted(ctx, tx, cmd, vote.VoteID); err != nil {
		return voting.CastResult{}, err
	}
	return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote}, nil
}

func (s *Store) rejectWithoutReservation(ctx context.Context, cmd voting.CastVoteCommand, attemptID uuid.UUID) (voting.CastResult, error) {
	var result voting.CastResult
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		now, err := txNow(ctx, tx)
		if err != nil {
			return err
		}
		att, err := lockAttempt(ctx, tx, attemptID)
		if err != nil {
			return err
		}
		if !att.state.Pending() {
			result, err = settledResult(ctx, tx, att)
			return err
		}
		result, err = finishAttempt(ctx, tx, att, voting.AttemptRejected, voting.RejectInsufficientCredit, false, now)
		return err
	})
	return result, err
}

// rejectAttempt rejects a reserved attempt and requests the release of its credit in the same
// transaction.
func rejectAttempt(ctx context.Context, tx pgx.Tx, att attempt, code voting.RejectionCode, now time.Time) (voting.CastResult, error) {
	return finishAttempt(ctx, tx, att, voting.AttemptRejected, code, true, now)
}

// finishAttempt moves a locked, pending attempt to a terminal non-accepted state, stores the
// rejection for idempotent replay and optionally emits CreditReleaseRequested.
func finishAttempt(ctx context.Context, tx pgx.Tx, att attempt, state voting.AttemptState, code voting.RejectionCode, release bool, now time.Time) (voting.CastResult, error) {
	if _, err := tx.Exec(ctx, `
		UPDATE voting.vote_attempt SET state = $2, rejection_code = $3, updated_at = $4
		 WHERE attempt_id = $1 AND state IN ('PENDING_RESERVATION', 'RESERVED')`,
		att.id, string(state), string(code), now); err != nil {
		return voting.CastResult{}, fmt.Errorf("finish attempt: %w", err)
	}
	if err := storeRejection(ctx, tx, att.actorID, att.campaignID, att.key, code); err != nil {
		return voting.CastResult{}, err
	}
	if release {
		if err := insertOutbox(ctx, tx, events.TypeCreditReleaseRequested, "vote_attempt", att.id.String(), att.id.String(),
			events.CreditReleaseRequestedV1{ReservationKey: att.id, ReservationID: att.reservationID, AccountID: att.actorID, Reason: string(code)}, now); err != nil {
			return voting.CastResult{}, err
		}
	}
	return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: code}, nil
}

// ResolveAttempt answers credit-service for an expired reservation. The answer is definitive
// except PENDING: a pending attempt younger than abandonAfter is left alone; an older one is
// atomically ABANDONED first, so RELEASE can never be followed by an acceptance.
func (s *Store) ResolveAttempt(ctx context.Context, attemptID uuid.UUID, abandonAfter time.Duration) (voting.Resolution, error) {
	res := voting.Resolution{AttemptID: attemptID}
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		now, err := txNow(ctx, tx)
		if err != nil {
			return err
		}
		a, err := scanAttempt(tx.QueryRow(ctx, `SELECT `+attemptColumns+` FROM voting.vote_attempt WHERE attempt_id = $1 FOR UPDATE`, attemptID))
		if errors.Is(err, pgx.ErrNoRows) {
			// Attempts are committed before credit is reserved, so an unknown key can never
			// produce a vote.
			res.Outcome, res.Reason = voting.ResolutionRelease, "UNKNOWN_ATTEMPT"
			return nil
		}
		if err != nil {
			return fmt.Errorf("lock attempt: %w", err)
		}
		switch {
		case a.state == voting.AttemptAccepted:
			res.Outcome, res.Reason = voting.ResolutionCapture, "VOTE_ACCEPTED"
		case !a.state.Pending():
			res.Outcome, res.Reason = voting.ResolutionRelease, *a.rejection
		case now.Sub(a.createdAt) < abandonAfter:
			res.Outcome, res.Reason = voting.ResolutionPending, "IN_PROGRESS"
		default:
			if _, err := finishAttempt(ctx, tx, a, voting.AttemptAbandoned, voting.RejectAttemptAbandoned, false, now); err != nil {
				return err
			}
			res.Outcome, res.Reason = voting.ResolutionRelease, string(voting.RejectAttemptAbandoned)
		}
		return nil
	})
	return res, err
}

// SweepStaleAttempts abandons pending attempts older than olderThan and requests the release
// of their credit. It returns the number of attempts abandoned.
func (s *Store) SweepStaleAttempts(ctx context.Context, olderThan time.Duration, batchSize int) (int, error) {
	total := 0
	for {
		n := 0
		err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
			now, err := txNow(ctx, tx)
			if err != nil {
				return err
			}
			rows, err := tx.Query(ctx, `
				SELECT `+attemptColumns+` FROM voting.vote_attempt
				 WHERE state IN ('PENDING_RESERVATION', 'RESERVED') AND created_at < $1
				 ORDER BY created_at
				 LIMIT $2
				   FOR UPDATE SKIP LOCKED`, now.Add(-olderThan), batchSize)
			if err != nil {
				return err
			}
			stale, err := pgx.CollectRows(rows, func(r pgx.CollectableRow) (attempt, error) { return scanAttempt(r) })
			if err != nil {
				return err
			}
			for _, a := range stale {
				if _, err := finishAttempt(ctx, tx, a, voting.AttemptAbandoned, voting.RejectAttemptAbandoned, true, now); err != nil {
					return err
				}
			}
			n = len(stale)
			return nil
		})
		if err != nil {
			return total, fmt.Errorf("sweep attempts: %w", err)
		}
		total += n
		if n < batchSize {
			return total, nil
		}
	}
}
