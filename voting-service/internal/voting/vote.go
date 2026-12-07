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

// AccessDeniedError means the actor does not meet the campaign's access policy (HTTP 403): its identity is below
// Required, or its account is younger than the campaign's minimum age (EligibleAt is then when it will be old enough;
// zero if the token does not say when the account was created). It is not stored for idempotency: signing in,
// verifying or waiting changes the outcome, and the retry carries a different token or happens later.
type AccessDeniedError struct {
	Required   IdentityLevel
	TooNew     bool
	EligibleAt time.Time
}

func (e *AccessDeniedError) Error() string {
	switch {
	case e.TooNew && e.EligibleAt.IsZero():
		return "this campaign requires an older account; refresh the access token and try again"
	case e.TooNew:
		return "this campaign requires an older account; it can vote from " + e.EligibleAt.UTC().Format(time.RFC3339)
	}
	return "this campaign requires an identity of at least " + string(e.Required)
}

// Code is the API error code: ACCOUNT_REQUIRED, VERIFICATION_REQUIRED or ACCOUNT_TOO_NEW.
func (e *AccessDeniedError) Code() string {
	switch {
	case e.TooNew:
		return "ACCOUNT_TOO_NEW"
	case e.Required == IdentityVerifiedAccount:
		return "VERIFICATION_REQUIRED"
	}
	return "ACCOUNT_REQUIRED"
}

// OtpRequiredError is returned when a campaign requires a fresh email OTP verification (otp_max_age_seconds)
// and the caller's token either omits otp_verified_at or carries one older than the campaign allows.
type OtpRequiredError struct {
	MaxAgeSeconds int
}

func (e *OtpRequiredError) Error() string {
	return fmt.Sprintf("email OTP verification within the last %d seconds is required for this campaign", e.MaxAgeSeconds)
}

// ValidationError reports a malformed command (HTTP 400). Not stored for idempotency.
type ValidationError struct{ Reason string }

func (e *ValidationError) Error() string { return "invalid request: " + e.Reason }

// CastVoteCommand is a request to cast votes for a candidate.
type CastVoteCommand struct {
	ActorID string
	// Identity is the verified identity level of the actor (from the access token).
	Identity IdentityLevel
	// AccountCreatedAt is when the actor's account registered (from the access token); zero for a
	// token issued before the claim existed.
	AccountCreatedAt time.Time
	// OtpVerifiedAt is when an email OTP was verified for this session (from the access token);
	// zero when the token has not been stepped up with an email OTP.
	OtpVerifiedAt time.Time
	// Signals describe where the request came from, for after-the-fact fraud review. They never take part
	// in the decision or in the idempotency fingerprint; nil records none.
	Signals        *RequestSignals
	CampaignID     uuid.UUID
	CandidateID    uuid.UUID
	VoteType       VoteType
	VoteCount      int
	IdempotencyKey string
}

// RequestSignals is a coarse, pseudonymous description of a vote request. Voting Core stores no personal
// data: the client address is reduced to its network (IPv4 /24, IPv6 /64) and hashed with a server secret.
type RequestSignals struct {
	ActorType        string    // ACCOUNT
	AccountCreatedAt time.Time // zero for old tokens
	NetworkKey       string    // keyed hash of the client network; empty if unknown
	UserAgentFamily  string    // chrome, safari, firefox, edge, curl, script, other or none
	ASN              uint32    // autonomous system of the client; 0 if unknown
	HostingNetwork   bool      // the ASN belongs to a cloud or hosting provider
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

// IdempotencyScope identifies one idempotency record: (actor, campaign, operation, key).
// The operation is always OperationCastVote for vote commands.
type IdempotencyScope struct {
	ActorID    string
	CampaignID uuid.UUID
	Key        string
}

// IdempotencyScope returns the scope of cmd's idempotency key.
func (c CastVoteCommand) IdempotencyScope() IdempotencyScope {
	return IdempotencyScope{ActorID: c.ActorID, CampaignID: c.CampaignID, Key: c.IdempotencyKey}
}

// Fingerprint identifies the request payload bound to an idempotency key. The actor,
// campaign and key are part of the record's primary key and are not repeated here.
func (c CastVoteCommand) Fingerprint() []byte {
	canonical := "v1|" + c.CandidateID.String() + "|" + string(c.VoteType) + "|" + strconv.Itoa(c.VoteCount)
	sum := sha256.Sum256([]byte(canonical))
	return sum[:]
}

// Vote is an accepted voting action. Serialization lives in the adapters (HTTP responses,
// event payloads), not here.
type Vote struct {
	VoteID                  uuid.UUID
	CampaignID              uuid.UUID
	CandidateID             uuid.UUID
	ActorID                 string
	VoteType                VoteType
	VoteCount               int
	Points                  int
	AcceptedAt              time.Time
	IdempotencyKey          string
	CampaignSnapshotVersion int64
	RuleSetVersion          int
	// Paid votes only.
	AttemptID           *uuid.UUID
	CreditReservationID *uuid.UUID
}

// NewVote builds the vote accepted for cmd under decision d at the transaction time now.
func NewVote(id uuid.UUID, cmd CastVoteCommand, campaign CampaignSnapshot, d Decision, now time.Time) Vote {
	return Vote{
		VoteID:                  id,
		CampaignID:              cmd.CampaignID,
		CandidateID:             cmd.CandidateID,
		ActorID:                 cmd.ActorID,
		VoteType:                cmd.VoteType,
		VoteCount:               cmd.VoteCount,
		Points:                  d.Points,
		AcceptedAt:              now,
		IdempotencyKey:          cmd.IdempotencyKey,
		CampaignSnapshotVersion: campaign.SnapshotVersion,
		RuleSetVersion:          campaign.RuleSetVersion,
	}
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
	// RejectAccessDenied is stored only for a paid attempt whose access policy changed between the credit
	// reservation and the commit. Before the reservation the same denial is a 403 that stores nothing.
	RejectAccessDenied RejectionCode = "ACCESS_DENIED"
	// RejectActorBlocked: a reviewer confirmed an integrity case naming the actor, who cannot vote in that campaign again.
	RejectActorBlocked RejectionCode = "ACTOR_BLOCKED"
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
	case RejectAccessDenied:
		return "the campaign's access policy no longer allows this vote; the reserved credit is released"
	case RejectActorBlocked:
		return "this account can no longer vote in this campaign after a fraud review"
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
