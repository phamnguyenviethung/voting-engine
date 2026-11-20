package voting

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"strconv"
	"time"

	"github.com/google/uuid"
)

// MaxVoteCount is a technical upper bound on votes in one request; campaign rules
// usually impose a lower business limit.
const MaxVoteCount = 1000

const (
	maxActorIDLength        = 128
	maxIdempotencyKeyLength = 128
)

// OperationCastVote scopes idempotency keys for the cast-vote command.
const OperationCastVote = "CAST_VOTE"

// VoteType distinguishes free votes from paid (credit-backed) votes.
type VoteType string

const (
	VoteFree VoteType = "FREE"
	VotePaid VoteType = "PAID"
)

// Sentinel errors. These outcomes are not stored in the idempotency record, so a retry
// with the same key can succeed later (for example once a campaign snapshot arrives).
var (
	ErrCampaignNotFound     = errors.New("campaign not found")
	ErrCandidateNotFound    = errors.New("candidate not found")
	ErrIdempotencyKeyReused = errors.New("idempotency key reused with a different request")
)

// ValidationError reports a malformed command (HTTP 400). Not stored for idempotency.
type ValidationError struct{ Reason string }

func (e *ValidationError) Error() string { return "invalid request: " + e.Reason }

// CastVoteCommand is a request to cast votes for a candidate.
type CastVoteCommand struct {
	ActorID        string
	CampaignID     uuid.UUID
	CandidateID    uuid.UUID
	VoteType       VoteType
	VoteCount      int
	IdempotencyKey string
}

// Validate performs structural validation independent of campaign state.
func (c CastVoteCommand) Validate() error {
	switch {
	case c.ActorID == "" || len(c.ActorID) > maxActorIDLength:
		return &ValidationError{fmt.Sprintf("actor id must be 1-%d characters", maxActorIDLength)}
	case !validIdempotencyKey(c.IdempotencyKey):
		return &ValidationError{fmt.Sprintf("idempotency key must be 1-%d printable ASCII characters", maxIdempotencyKeyLength)}
	case c.CampaignID == uuid.Nil:
		return &ValidationError{"campaign id is required"}
	case c.CandidateID == uuid.Nil:
		return &ValidationError{"candidate_id is required"}
	case c.VoteType != VoteFree && c.VoteType != VotePaid:
		return &ValidationError{fmt.Sprintf("unknown vote_type %q", c.VoteType)}
	case c.VoteCount < 1 || c.VoteCount > MaxVoteCount:
		return &ValidationError{fmt.Sprintf("vote_count must be between 1 and %d", MaxVoteCount)}
	}
	return nil
}

func validIdempotencyKey(k string) bool {
	if k == "" || len(k) > maxIdempotencyKeyLength {
		return false
	}
	for i := 0; i < len(k); i++ {
		if k[i] < 0x21 || k[i] > 0x7e {
			return false
		}
	}
	return true
}

// Fingerprint identifies the request payload bound to an idempotency key. The actor,
// campaign and key are part of the record's primary key and are not repeated here.
func (c CastVoteCommand) Fingerprint() []byte {
	canonical := "v1|" + c.CandidateID.String() + "|" + string(c.VoteType) + "|" + strconv.Itoa(c.VoteCount)
	sum := sha256.Sum256([]byte(canonical))
	return sum[:]
}

// Vote is an accepted voting action.
type Vote struct {
	VoteID                  uuid.UUID `json:"vote_id"`
	CampaignID              uuid.UUID `json:"campaign_id"`
	CandidateID             uuid.UUID `json:"candidate_id"`
	ActorID                 string    `json:"actor_id"`
	VoteType                VoteType  `json:"vote_type"`
	VoteCount               int       `json:"vote_count"`
	Points                  int       `json:"points"`
	AcceptedAt              time.Time `json:"accepted_at"`
	IdempotencyKey          string    `json:"idempotency_key"`
	CampaignSnapshotVersion int64     `json:"campaign_snapshot_version"`
	RuleSetVersion          int       `json:"rule_set_version"`
	// Paid votes only.
	AttemptID           *uuid.UUID `json:"attempt_id,omitempty"`
	CreditReservationID *uuid.UUID `json:"credit_reservation_id,omitempty"`
}

// Outcome is the final result of a cast-vote attempt.
type Outcome string

const (
	OutcomeAccepted Outcome = "ACCEPTED"
	OutcomeRejected Outcome = "REJECTED"
)

// RejectionCode is a business reason for rejecting a vote. Rejections are final for the
// idempotency key that produced them.
type RejectionCode string

const (
	RejectCampaignNotAccepting RejectionCode = "CAMPAIGN_NOT_ACCEPTING_VOTES"
	RejectCandidateNotEligible RejectionCode = "CANDIDATE_NOT_ELIGIBLE"
	RejectVoteCountExceeded    RejectionCode = "VOTE_COUNT_EXCEEDS_LIMIT"
	RejectQuotaExceeded        RejectionCode = "QUOTA_EXCEEDED"
	RejectPaidVotingDisabled   RejectionCode = "PAID_VOTING_DISABLED"
	RejectInsufficientCredit   RejectionCode = "INSUFFICIENT_CREDIT"
	// RejectAttemptAbandoned is final: the attempt timed out before its outcome was decided
	// and its credit reservation is released. Retrying requires a new idempotency key.
	RejectAttemptAbandoned RejectionCode = "ATTEMPT_ABANDONED"
)

// Message returns a human-readable description of the rejection.
func (c RejectionCode) Message() string {
	switch c {
	case RejectCampaignNotAccepting:
		return "the campaign is not accepting votes"
	case RejectCandidateNotEligible:
		return "the candidate is not eligible for votes"
	case RejectVoteCountExceeded:
		return "vote_count exceeds the campaign limit per request"
	case RejectQuotaExceeded:
		return "the voting quota for this period is exhausted"
	case RejectPaidVotingDisabled:
		return "paid voting is not enabled for this campaign"
	case RejectInsufficientCredit:
		return "the credit balance is insufficient"
	case RejectAttemptAbandoned:
		return "the vote attempt was abandoned; retry with a new Idempotency-Key"
	}
	return string(c)
}

// CastResult is returned for both first executions and idempotent replays.
type CastResult struct {
	Outcome   Outcome
	Vote      *Vote         // set when Outcome is ACCEPTED
	Rejection RejectionCode // set when Outcome is REJECTED
	Replayed  bool
}
