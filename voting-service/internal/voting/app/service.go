// Package app holds Voting Core's write-side use cases: casting votes (free votes in one
// transaction; paid votes through the credit reservation saga) and
// resolving paid vote attempts. It orchestrates the pure domain package voting through ports;
// storage and the credit service are adapters (pgstore, creditclient).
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

const (
	// DefaultIdempotencyTTL is how long idempotency records are retained.
	DefaultIdempotencyTTL = 7 * 24 * time.Hour
	// DefaultReservationTTL is how long credit-service holds a reservation before asking
	// Voting Core for the attempt's resolution.
	DefaultReservationTTL = 10 * time.Minute
)

// Service implements the vote use cases.
type Service struct {
	tx             TxRunner
	history        VoteHistory
	credit         voting.CreditReserver
	reservationTTL time.Duration
	idempotencyTTL time.Duration
	newID          func() uuid.UUID
}

// Option configures a Service.
type Option func(*Service)

// WithCredit enables paid votes using reserver.
func WithCredit(reserver voting.CreditReserver, reservationTTL time.Duration) Option {
	return func(s *Service) { s.credit, s.reservationTTL = reserver, reservationTTL }
}

// New returns a Service. history may be nil if vote history is not served.
func New(tx TxRunner, history VoteHistory, opts ...Option) *Service {
	s := &Service{
		tx: tx, history: history,
		reservationTTL: DefaultReservationTTL, idempotencyTTL: DefaultIdempotencyTTL,
		newID: func() uuid.UUID { return uuid.Must(uuid.NewV7()) },
	}
	for _, o := range opts {
		o(s)
	}
	return s
}

// CastVote accepts or rejects a vote. A nil error means the outcome has been committed (or
// was replayed from a committed record). On error the client may retry with the same key:
// either nothing was recorded, or a pending paid attempt is resumed.
func (s *Service) CastVote(ctx context.Context, cmd voting.CastVoteCommand) (voting.CastResult, error) {
	if err := cmd.Validate(); err != nil {
		return voting.CastResult{}, err
	}
	if cmd.VoteType == voting.VotePaid {
		return s.castPaidVote(ctx, cmd)
	}
	var result voting.CastResult
	err := s.tx.InTx(ctx, func(tx Tx) error {
		var err error
		result, err = s.castFreeVote(ctx, tx, cmd)
		return err
	})
	if err != nil {
		return voting.CastResult{}, err
	}
	return result, nil
}

// ListActorVotes returns an actor's accepted votes, newest first.
func (s *Service) ListActorVotes(ctx context.Context, q voting.HistoryQuery) (voting.VotePage, error) {
	if s.history == nil {
		return voting.VotePage{}, errors.New("vote history is not configured")
	}
	return s.history.ListActorVotes(ctx, q)
}

func (s *Service) castFreeVote(ctx context.Context, tx Tx, cmd voting.CastVoteCommand) (voting.CastResult, error) {
	now, err := tx.Now(ctx)
	if err != nil {
		return voting.CastResult{}, err
	}
	rec, claimed, err := s.claimKey(ctx, tx, cmd, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !claimed {
		if rec.Status != IdempotencyCompleted {
			return voting.CastResult{}, fmt.Errorf("idempotency record in unexpected state %q", rec.Status)
		}
		return replay(ctx, tx, rec)
	}

	campaign, candidate, err := tx.LoadCampaignAndCandidate(ctx, cmd.CampaignID, cmd.CandidateID)
	if err != nil {
		return voting.CastResult{}, err
	}
	decision, err := voting.Decide(campaign, candidate, cmd, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if decision.Rejection != "" {
		return completeRejected(ctx, tx, cmd.IdempotencyScope(), decision.Rejection)
	}
	blocked, err := tx.ActorBlocked(ctx, cmd.CampaignID, cmd.ActorID)
	if err != nil {
		return voting.CastResult{}, err
	}
	if blocked {
		return completeRejected(ctx, tx, cmd.IdempotencyScope(), voting.RejectActorBlocked)
	}
	// Quota claims are all-or-nothing: if a later claim fails, earlier ones are undone while
	// the idempotency record survives to store the rejection.
	ok, err := tx.ClaimQuotas(ctx, cmd.ActorID, cmd.CampaignID, decision.Claims, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !ok {
		return completeRejected(ctx, tx, cmd.IdempotencyScope(), voting.RejectQuotaExceeded)
	}

	vote := voting.NewVote(s.newID(), cmd, campaign, decision, now)
	if err := acceptVote(ctx, tx, vote, 0, cmd.Signals); err != nil {
		return voting.CastResult{}, err
	}
	if err := tx.CompleteAccepted(ctx, cmd.IdempotencyScope(), vote.VoteID); err != nil {
		return voting.CastResult{}, err
	}
	return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote}, nil
}

// claimKey claims cmd's idempotency key. If another request already owns it, the committed
// record is returned instead (after verifying it belongs to the same request payload).
func (s *Service) claimKey(ctx context.Context, tx Tx, cmd voting.CastVoteCommand, now time.Time) (IdempotencyRecord, bool, error) {
	scope := cmd.IdempotencyScope()
	claimed, err := tx.ClaimIdempotencyKey(ctx, scope, cmd.Fingerprint(), now, now.Add(s.idempotencyTTL))
	if err != nil || claimed {
		return IdempotencyRecord{}, claimed, err
	}
	rec, err := tx.ReadIdempotency(ctx, scope)
	if err != nil {
		return rec, false, err
	}
	if string(rec.Fingerprint) != string(cmd.Fingerprint()) {
		return rec, false, voting.ErrIdempotencyKeyReused
	}
	return rec, false, nil
}

// replay rebuilds the original result of a COMPLETED record.
func replay(ctx context.Context, tx Tx, rec IdempotencyRecord) (voting.CastResult, error) {
	if rec.Outcome == nil {
		return voting.CastResult{}, errors.New("completed idempotency record without outcome")
	}
	switch *rec.Outcome {
	case voting.OutcomeAccepted:
		vote, err := tx.LoadVote(ctx, *rec.VoteID)
		if err != nil {
			return voting.CastResult{}, err
		}
		return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote, Replayed: true}, nil
	case voting.OutcomeRejected:
		return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: *rec.RejectionCode, Replayed: true}, nil
	}
	return voting.CastResult{}, fmt.Errorf("unknown stored outcome %q", *rec.Outcome)
}

func completeRejected(ctx context.Context, tx Tx, scope voting.IdempotencyScope, code voting.RejectionCode) (voting.CastResult, error) {
	if err := tx.CompleteRejected(ctx, scope, code); err != nil {
		return voting.CastResult{}, err
	}
	return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: code}, nil
}

// acceptVote writes the vote, its ledger entry, the VoteAccepted event and, when the request carried signals, the
// VoteSignalsRecorded event. creditAmount is the captured amount for paid votes (0 for free votes).
func acceptVote(ctx context.Context, tx Tx, v voting.Vote, creditAmount int64, signals *voting.RequestSignals) error {
	entryID, err := tx.InsertVote(ctx, v)
	if err != nil {
		return err
	}
	if signals != nil {
		payload := events.VoteSignalsRecordedV1{
			VoteID: v.VoteID, CampaignID: v.CampaignID, CandidateID: v.CandidateID, ActorID: v.ActorID,
			ActorType: signals.ActorType, VoteType: string(v.VoteType), VoteCount: v.VoteCount, Points: v.Points,
			AcceptedAt: v.AcceptedAt, NetworkKey: signals.NetworkKey, UserAgentFamily: signals.UserAgentFamily,
			ASN: signals.ASN, HostingNetwork: signals.HostingNetwork,
		}
		if !signals.AccountCreatedAt.IsZero() {
			created := signals.AccountCreatedAt.UTC()
			payload.AccountCreatedAt = &created
		}
		if err := tx.AppendOutbox(ctx, OutboxEvent{
			Type: events.TypeVoteSignalsRecorded, AggregateType: "vote", AggregateID: v.VoteID.String(),
			PartitionKey: v.CampaignID.String(), OccurredAt: v.AcceptedAt, Payload: payload,
		}); err != nil {
			return err
		}
	}
	return tx.AppendOutbox(ctx, OutboxEvent{
		Type: events.TypeVoteAccepted, AggregateType: "vote", AggregateID: v.VoteID.String(),
		PartitionKey: v.CandidateID.String(), OccurredAt: v.AcceptedAt,
		Payload: events.VoteAcceptedV1{
			VoteID: v.VoteID, CampaignID: v.CampaignID, CandidateID: v.CandidateID, ActorID: v.ActorID,
			VoteType: string(v.VoteType), VoteCount: v.VoteCount, Points: v.Points, AcceptedAt: v.AcceptedAt,
			LedgerEntryID: entryID, CampaignSnapshotVersion: v.CampaignSnapshotVersion, RuleSetVersion: v.RuleSetVersion,
			AttemptID: v.AttemptID, ReservationID: v.CreditReservationID, CreditAmount: creditAmount,
		},
	})
}
