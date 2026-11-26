package voting

import (
	"context"
	"errors"
	"time"

	"github.com/google/uuid"
)

// ErrInsufficientCredit is a definitive answer from the credit service.
var ErrInsufficientCredit = errors.New("insufficient credit")

// ErrCreditUnavailable means the reservation request was not sent: credit-service keeps failing, or too many
// reservations are already in flight. The attempt stays pending, like any unknown outcome, and a retry with the same
// idempotency key resumes it.
var ErrCreditUnavailable = errors.New("credit service unavailable")

// ErrAttemptNotFound means no paid vote attempt exists with the given id.
var ErrAttemptNotFound = errors.New("vote attempt not found")

// ErrPaidVotingUnavailable means this deployment has no credit service configured.
var ErrPaidVotingUnavailable = errors.New("paid voting is not available")

// ReservationRequest asks the credit service to hold credit for a paid vote attempt.
// ReservationKey makes the call idempotent: retries return the same reservation. Credit is
// scoped per campaign (ADR-0012), so the balance is the one of (AccountID, CampaignID).
type ReservationRequest struct {
	ReservationKey uuid.UUID
	AccountID      string
	CampaignID     uuid.UUID
	Amount         int64
	TTL            time.Duration
}

// Reservation is the credit service's view of a reservation.
type Reservation struct {
	ReservationID uuid.UUID
	State         string // RESERVED, CAPTURED or RELEASED
}

// CreditReserver reserves credit. Any error other than ErrInsufficientCredit means the
// outcome is unknown and the call may be retried with the same key.
type CreditReserver interface {
	Reserve(ctx context.Context, req ReservationRequest) (Reservation, error)
}

// AttemptState is the saga state of a paid vote attempt (ADR-0006).
type AttemptState string

const (
	AttemptPendingReservation AttemptState = "PENDING_RESERVATION"
	AttemptReserved           AttemptState = "RESERVED"
	AttemptAccepted           AttemptState = "ACCEPTED"
	AttemptRejected           AttemptState = "REJECTED"
	AttemptAbandoned          AttemptState = "ABANDONED"
)

// Pending reports whether the attempt's outcome is still undecided.
func (s AttemptState) Pending() bool {
	return s == AttemptPendingReservation || s == AttemptReserved
}

// ResolutionOutcome tells the credit service what to do with an expired reservation.
type ResolutionOutcome string

const (
	// ResolutionCapture: the vote was accepted; the reservation must be captured.
	ResolutionCapture ResolutionOutcome = "CAPTURE"
	// ResolutionRelease: the vote can never be accepted; the reservation may be released.
	ResolutionRelease ResolutionOutcome = "RELEASE"
	// ResolutionPending: still undecided; ask again later. Never release in this state.
	ResolutionPending ResolutionOutcome = "PENDING"
)

// Resolution is a definitive (or explicitly pending) answer about an attempt's outcome.
type Resolution struct {
	AttemptID uuid.UUID
	Outcome   ResolutionOutcome
	Reason    string
}
