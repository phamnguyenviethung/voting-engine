package app

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
)

// Paid vote saga:
//
//	Txn A  claim idempotency key, evaluate rules, create attempt PENDING_RESERVATION
//	HTTP   reserve credit (idempotent by reservation_key = attempt_id), outside any transaction
//	Txn B  lock attempt, re-evaluate rules and quota, accept (VoteAccepted → capture) or
//	       reject (CreditReleaseRequested → release)
//
// A crash or timeout anywhere leaves the attempt pending: a client retry with the same key
// resumes it, and the sweeper or the resolution endpoint eventually abandons it. ABANDONED is
// terminal, so a release can never race with a late acceptance.

func (s *Service) castPaidVote(ctx context.Context, cmd voting.CastVoteCommand) (voting.CastResult, error) {
	if s.credit == nil {
		return voting.CastResult{}, voting.ErrPaidVotingUnavailable
	}

	// Txn A.
	var att voting.Attempt
	var done *voting.CastResult
	err := s.tx.InTx(ctx, func(tx Tx) error {
		now, err := tx.Now(ctx)
		if err != nil {
			return err
		}
		rec, claimed, err := s.claimKey(ctx, tx, cmd, now)
		if err != nil {
			return err
		}
		if !claimed {
			switch rec.Status {
			case IdempotencyCompleted:
				r, err := replay(ctx, tx, rec)
				done = &r
				return err
			case IdempotencyPending: // resume the existing attempt
				att, err = tx.GetAttempt(ctx, *rec.AttemptID)
				return err
			}
			return fmt.Errorf("idempotency record in unexpected state %q", rec.Status)
		}

		campaign, candidate, err := tx.LoadCampaignAndCandidate(ctx, cmd.CampaignID, cmd.CandidateID)
		if err != nil {
			return err
		}
		decision, err := voting.Decide(campaign, candidate, cmd, now)
		if err != nil {
			return err
		}
		if decision.Rejection != "" {
			// Fail fast without touching credit; Txn B would reject it anyway.
			r, err := completeRejected(ctx, tx, cmd.IdempotencyScope(), decision.Rejection)
			done = &r
			return err
		}
		blocked, err := tx.ActorBlocked(ctx, cmd.CampaignID, cmd.ActorID)
		if err != nil {
			return err
		}
		if blocked {
			r, err := completeRejected(ctx, tx, cmd.IdempotencyScope(), voting.RejectActorBlocked)
			done = &r
			return err
		}

		att = voting.NewAttempt(s.newID(), cmd, decision.CreditAmount, now)
		if err := tx.CreateAttempt(ctx, att); err != nil {
			return err
		}
		return tx.MarkIdempotencyPending(ctx, cmd.IdempotencyScope(), att.ID)
	})
	if err != nil {
		return voting.CastResult{}, err
	}
	if done != nil {
		return *done, nil
	}
	if !att.State.Pending() {
		// Resumed an attempt that was decided after its idempotency record was read.
		return s.settled(ctx, att.ID)
	}

	// Reserve outside any transaction: no locks are held across the network call.
	res, err := s.credit.Reserve(ctx, voting.ReservationRequest{
		ReservationKey: att.ID, AccountID: cmd.ActorID, CampaignID: cmd.CampaignID, Amount: att.Amount,
		TTL: s.reservationTTL,
	})
	if errors.Is(err, voting.ErrInsufficientCredit) {
		return s.rejectWithoutReservation(ctx, att.ID)
	}
	if err != nil {
		// Unknown outcome: the attempt stays pending; a retry with the same key resumes it.
		return voting.CastResult{}, fmt.Errorf("reserve credit: %w", err)
	}

	// Txn B.
	var result voting.CastResult
	err = s.tx.InTx(ctx, func(tx Tx) error {
		var err error
		result, err = s.commitPaidVote(ctx, tx, cmd, att.ID, res)
		return err
	})
	if err != nil {
		return voting.CastResult{}, err
	}
	return result, nil
}

func (s *Service) commitPaidVote(ctx context.Context, tx Tx, cmd voting.CastVoteCommand, attemptID uuid.UUID, res voting.Reservation) (voting.CastResult, error) {
	now, err := tx.Now(ctx)
	if err != nil {
		return voting.CastResult{}, err
	}
	// The row lock serializes concurrent resumes of the same attempt, the sweeper and the
	// resolution endpoint.
	att, err := tx.LockAttempt(ctx, attemptID)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !att.State.Pending() {
		return settledResult(ctx, tx, att)
	}
	if res.State != "RESERVED" {
		// A pending attempt can only have a live reservation; anything else is a bug elsewhere.
		return voting.CastResult{}, fmt.Errorf("attempt %s is pending but reservation %s is %s", att.ID, res.ReservationID, res.State)
	}
	if err := tx.MarkAttemptReserved(ctx, att.ID, res.ReservationID, now); err != nil {
		return voting.CastResult{}, err
	}
	att.State, att.ReservationID = voting.AttemptReserved, &res.ReservationID

	campaign, candidate, err := tx.LoadCampaignAndCandidate(ctx, cmd.CampaignID, cmd.CandidateID)
	if err != nil {
		return voting.CastResult{}, err
	}
	decision, err := voting.Decide(campaign, candidate, cmd, now)
	var denied *voting.AccessDeniedError
	var otpReq *voting.OtpRequiredError
	if errors.As(err, &denied) || errors.As(err, &otpReq) {
		// Txn A allowed this request, so the campaign's access rules changed while the reservation was in flight.
		// Returning the error would roll the attempt back to pending and hold the credit until the sweeper runs;
		// reject it for good and release the credit now.
		return finishAttempt(ctx, tx, att, voting.AttemptRejected, voting.RejectAccessDenied, true, now)
	}
	if err != nil {
		return voting.CastResult{}, err
	}
	if decision.Rejection != "" {
		return finishAttempt(ctx, tx, att, voting.AttemptRejected, decision.Rejection, true, now)
	}
	blocked, err := tx.ActorBlocked(ctx, cmd.CampaignID, cmd.ActorID)
	if err != nil {
		return voting.CastResult{}, err
	}
	if blocked {
		return finishAttempt(ctx, tx, att, voting.AttemptRejected, voting.RejectActorBlocked, true, now)
	}
	ok, err := tx.ClaimQuotas(ctx, cmd.ActorID, cmd.CampaignID, decision.Claims, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !ok {
		return finishAttempt(ctx, tx, att, voting.AttemptRejected, voting.RejectQuotaExceeded, true, now)
	}

	vote := voting.NewVote(s.newID(), cmd, campaign, decision, now)
	vote.AttemptID, vote.CreditReservationID = &att.ID, att.ReservationID
	if err := acceptVote(ctx, tx, vote, att.Amount, cmd.Signals); err != nil {
		return voting.CastResult{}, err
	}
	if err := tx.MarkAttemptAccepted(ctx, att.ID, vote.VoteID, now); err != nil {
		return voting.CastResult{}, err
	}
	if err := tx.CompleteAccepted(ctx, cmd.IdempotencyScope(), vote.VoteID); err != nil {
		return voting.CastResult{}, err
	}
	return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote}, nil
}

// settled returns the result of an attempt that is already decided.
func (s *Service) settled(ctx context.Context, attemptID uuid.UUID) (voting.CastResult, error) {
	var result voting.CastResult
	err := s.tx.InTx(ctx, func(tx Tx) error {
		a, err := tx.LockAttempt(ctx, attemptID)
		if err != nil {
			return err
		}
		result, err = settledResult(ctx, tx, a)
		return err
	})
	return result, err
}

// rejectWithoutReservation rejects an attempt for which credit-service definitively refused
// a reservation; there is nothing to release.
func (s *Service) rejectWithoutReservation(ctx context.Context, attemptID uuid.UUID) (voting.CastResult, error) {
	var result voting.CastResult
	err := s.tx.InTx(ctx, func(tx Tx) error {
		now, err := tx.Now(ctx)
		if err != nil {
			return err
		}
		att, err := tx.LockAttempt(ctx, attemptID)
		if err != nil {
			return err
		}
		if !att.State.Pending() {
			result, err = settledResult(ctx, tx, att)
			return err
		}
		result, err = finishAttempt(ctx, tx, att, voting.AttemptRejected, voting.RejectInsufficientCredit, false, now)
		return err
	})
	return result, err
}

// settledResult converts a decided attempt into the result a retry receives.
func settledResult(ctx context.Context, tx Tx, a voting.Attempt) (voting.CastResult, error) {
	switch a.State {
	case voting.AttemptAccepted:
		v, err := tx.LoadVote(ctx, *a.VoteID)
		if err != nil {
			return voting.CastResult{}, err
		}
		return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &v, Replayed: true}, nil
	case voting.AttemptRejected, voting.AttemptAbandoned:
		return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: *a.Rejection, Replayed: true}, nil
	}
	return voting.CastResult{}, fmt.Errorf("attempt %s is still %s", a.ID, a.State)
}

// finishAttempt moves a locked, pending attempt to a terminal non-accepted state, stores the
// rejection for idempotent replay and, if release is set, asks credit-service to release the
// reservation (CreditReleaseRequested) in the same transaction.
func finishAttempt(ctx context.Context, tx Tx, att voting.Attempt, state voting.AttemptState, code voting.RejectionCode, release bool, now time.Time) (voting.CastResult, error) {
	if err := tx.FinishAttempt(ctx, att.ID, state, code, now); err != nil {
		return voting.CastResult{}, err
	}
	if err := tx.CompleteRejected(ctx, att.IdempotencyScope(), code); err != nil {
		return voting.CastResult{}, err
	}
	if release {
		if err := tx.AppendOutbox(ctx, OutboxEvent{
			Type: events.TypeCreditReleaseRequested, AggregateType: "vote_attempt", AggregateID: att.ID.String(),
			PartitionKey: att.ID.String(), OccurredAt: now,
			Payload: events.CreditReleaseRequestedV1{ReservationKey: att.ID, ReservationID: att.ReservationID,
				AccountID: att.ActorID, Reason: string(code)},
		}); err != nil {
			return voting.CastResult{}, err
		}
	}
	return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: code}, nil
}

// ResolveAttempt answers credit-service for an expired reservation. The answer is definitive
// except PENDING: a pending attempt younger than abandonAfter is left alone; an older one is
// atomically ABANDONED first, so RELEASE can never be followed by an acceptance.
func (s *Service) ResolveAttempt(ctx context.Context, attemptID uuid.UUID, abandonAfter time.Duration) (voting.Resolution, error) {
	var res voting.Resolution
	err := s.tx.InTx(ctx, func(tx Tx) error {
		now, err := tx.Now(ctx)
		if err != nil {
			return err
		}
		a, err := tx.LockAttempt(ctx, attemptID)
		if errors.Is(err, voting.ErrAttemptNotFound) {
			res = voting.UnknownAttemptResolution(attemptID)
			return nil
		}
		if err != nil {
			return err
		}
		r, abandon := a.Resolve(now, abandonAfter)
		if abandon {
			if _, err := finishAttempt(ctx, tx, a, voting.AttemptAbandoned, voting.RejectAttemptAbandoned, false, now); err != nil {
				return err
			}
		}
		res = r
		return nil
	})
	return res, err
}

// SweepStaleAttempts abandons pending attempts older than olderThan and requests the release
// of their credit. It returns the number of attempts abandoned.
func (s *Service) SweepStaleAttempts(ctx context.Context, olderThan time.Duration, batchSize int) (int, error) {
	total := 0
	for {
		n := 0
		err := s.tx.InTx(ctx, func(tx Tx) error {
			now, err := tx.Now(ctx)
			if err != nil {
				return err
			}
			stale, err := tx.LockStaleAttempts(ctx, now.Add(-olderThan), batchSize)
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
