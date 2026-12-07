package app

import (
	"context"
	"errors"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
)

// TxRunner runs units of work. Each call is one READ COMMITTED database transaction: every
// Tx method called inside fn commits or rolls back together.
type TxRunner interface {
	InTx(ctx context.Context, fn func(tx Tx) error) error
}

// Tx is the transactional persistence port of Voting Core's write side. Methods do exactly
// one storage operation each and make no business decisions; atomicity that the database
// must guarantee (conditional quota upserts, row locks) is stated per method.
type Tx interface {
	// Now returns the transaction timestamp: the single clock for window checks, quota
	// periods and accepted_at.
	Now(ctx context.Context) (time.Time, error)

	// ClaimIdempotencyKey inserts an IN_PROGRESS record. A concurrent transaction holding the
	// same key makes this wait until it commits (→ false) or aborts (→ true).
	ClaimIdempotencyKey(ctx context.Context, scope voting.IdempotencyScope, fingerprint []byte, now, expiresAt time.Time) (bool, error)
	// ReadIdempotency loads a committed record; ErrIdempotencyRecordGone if it was deleted.
	ReadIdempotency(ctx context.Context, scope voting.IdempotencyScope) (IdempotencyRecord, error)
	CompleteAccepted(ctx context.Context, scope voting.IdempotencyScope, voteID uuid.UUID) error
	CompleteRejected(ctx context.Context, scope voting.IdempotencyScope, code voting.RejectionCode) error
	MarkIdempotencyPending(ctx context.Context, scope voting.IdempotencyScope, attemptID uuid.UUID) error

	// LoadCampaignAndCandidate reads both snapshots consistently (one statement).
	LoadCampaignAndCandidate(ctx context.Context, campaignID, candidateID uuid.UUID) (voting.CampaignSnapshot, voting.CandidateSnapshot, error)
	// ActorBlocked reports whether a fraud review barred the actor from the campaign. Until this transaction ends,
	// a concurrent block of the actor waits, so a vote accepted after a false answer is visible to the review.
	ActorBlocked(ctx context.Context, campaignID uuid.UUID, actorID string) (bool, error)
	// ClaimQuotas atomically consumes every claim or none; false if any limit would be exceeded.
	ClaimQuotas(ctx context.Context, actorID string, campaignID uuid.UUID, claims []voting.QuotaClaim, now time.Time) (bool, error)

	// InsertVote writes the vote and its VOTE_ACCEPTED ledger entry; returns the entry id.
	InsertVote(ctx context.Context, v voting.Vote) (ledgerEntryID int64, err error)
	LoadVote(ctx context.Context, id uuid.UUID) (voting.Vote, error)

	CreateAttempt(ctx context.Context, a voting.Attempt) error
	GetAttempt(ctx context.Context, id uuid.UUID) (voting.Attempt, error)
	// LockAttempt reads with a row lock (FOR UPDATE); voting.ErrAttemptNotFound if absent.
	LockAttempt(ctx context.Context, id uuid.UUID) (voting.Attempt, error)
	// LockStaleAttempts locks pending attempts created before cutoff (FOR UPDATE SKIP LOCKED).
	LockStaleAttempts(ctx context.Context, cutoff time.Time, limit int) ([]voting.Attempt, error)
	MarkAttemptReserved(ctx context.Context, id, reservationID uuid.UUID, now time.Time) error
	MarkAttemptAccepted(ctx context.Context, id, voteID uuid.UUID, now time.Time) error
	// FinishAttempt moves a pending attempt to a terminal non-accepted state.
	FinishAttempt(ctx context.Context, id uuid.UUID, state voting.AttemptState, code voting.RejectionCode, now time.Time) error

	// AppendOutbox records an integration event in the same transaction.
	AppendOutbox(ctx context.Context, e OutboxEvent) error
}

// VoteHistory is the read side used for an actor's vote history.
type VoteHistory interface {
	ListActorVotes(ctx context.Context, q voting.HistoryQuery) (voting.VotePage, error)
}

// IdempotencyStatus is the lifecycle of an idempotency record.
type IdempotencyStatus string

const (
	IdempotencyInProgress IdempotencyStatus = "IN_PROGRESS"
	IdempotencyPending    IdempotencyStatus = "PENDING" // a paid attempt is in flight
	IdempotencyCompleted  IdempotencyStatus = "COMPLETED"
)

// IdempotencyRecord is the stored state of an idempotency key.
type IdempotencyRecord struct {
	Fingerprint   []byte
	Status        IdempotencyStatus
	Outcome       *voting.Outcome
	RejectionCode *voting.RejectionCode
	VoteID        *uuid.UUID
	AttemptID     *uuid.UUID
}

// ErrIdempotencyRecordGone: an expired record was deleted between the key conflict and the
// read. Nothing was recorded for this request, so the client may retry.
var ErrIdempotencyRecordGone = errors.New("idempotency record disappeared during replay")

// OutboxEvent is an integration event written in the business transaction.
type OutboxEvent struct {
	Type          string
	AggregateType string
	AggregateID   string
	PartitionKey  string
	Payload       any
	OccurredAt    time.Time
}
