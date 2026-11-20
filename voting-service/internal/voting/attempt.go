package voting

import (
	"time"

	"github.com/google/uuid"
)

// Attempt is one paid vote attempt: the instance of the reservation saga (ADR-0006).
//
//	PENDING_RESERVATION → RESERVED → ACCEPTED | REJECTED
//	any pending state   → ABANDONED (timeout; terminal, so a release never races a late acceptance)
//
// The credit amount is fixed when the attempt is created: it is the amount reserved and captured.
type Attempt struct {
	ID             uuid.UUID
	ActorID        string
	CampaignID     uuid.UUID
	CandidateID    uuid.UUID
	VoteCount      int
	IdempotencyKey string
	State          AttemptState
	Amount         int64
	ReservationID  *uuid.UUID
	Rejection      *RejectionCode
	VoteID         *uuid.UUID
	CreatedAt      time.Time
}

// NewAttempt starts a paid vote attempt for cmd costing amount credits.
func NewAttempt(id uuid.UUID, cmd CastVoteCommand, amount int64, now time.Time) Attempt {
	return Attempt{
		ID: id, ActorID: cmd.ActorID, CampaignID: cmd.CampaignID, CandidateID: cmd.CandidateID,
		VoteCount: cmd.VoteCount, IdempotencyKey: cmd.IdempotencyKey,
		State: AttemptPendingReservation, Amount: amount, CreatedAt: now,
	}
}

// IdempotencyScope returns the scope of the idempotency record that owns this attempt.
func (a Attempt) IdempotencyScope() IdempotencyScope {
	return IdempotencyScope{ActorID: a.ActorID, CampaignID: a.CampaignID, Key: a.IdempotencyKey}
}

// Resolve answers credit-service about this attempt's reservation at instant now. The answer
// is definitive except PENDING. A pending attempt older than abandonAfter must be abandoned
// first (abandon = true): only then is RELEASE safe, because ABANDONED is terminal.
func (a Attempt) Resolve(now time.Time, abandonAfter time.Duration) (res Resolution, abandon bool) {
	res.AttemptID = a.ID
	switch {
	case a.State == AttemptAccepted:
		res.Outcome, res.Reason = ResolutionCapture, "VOTE_ACCEPTED"
	case !a.State.Pending():
		res.Outcome, res.Reason = ResolutionRelease, string(*a.Rejection)
	case now.Sub(a.CreatedAt) < abandonAfter:
		res.Outcome, res.Reason = ResolutionPending, "IN_PROGRESS"
	default:
		res.Outcome, res.Reason, abandon = ResolutionRelease, string(RejectAttemptAbandoned), true
	}
	return res, abandon
}

// UnknownAttemptResolution answers for an attempt id that does not exist. Attempts are
// committed before credit is reserved, so an unknown key can never produce a vote.
func UnknownAttemptResolution(id uuid.UUID) Resolution {
	return Resolution{AttemptID: id, Outcome: ResolutionRelease, Reason: "UNKNOWN_ATTEMPT"}
}
