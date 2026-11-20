// Package pgstore implements Voting Core use cases on PostgreSQL.
//
// Free votes are accepted in a single transaction (ADR-0002) that writes the idempotency
// record (ADR-0003), quota counters (ADR-0004), the vote, its ledger entry and the outbox
// event (ADR-0007). Paid votes add a credit reservation saga around that transaction
// (ADR-0006, paid.go).
package pgstore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
)

// DefaultIdempotencyTTL is how long idempotency records are retained.
const DefaultIdempotencyTTL = 7 * 24 * time.Hour

// Store implements Voting Core use cases.
type Store struct {
	pool           *pgxpool.Pool
	idempotencyTTL time.Duration
	credit         voting.CreditReserver
	reservationTTL time.Duration
}

// Option configures a Store.
type Option func(*Store)

// WithCredit enables paid votes using reserver. reservationTTL is how long credit-service
// holds a reservation before asking Voting Core for the attempt's resolution.
func WithCredit(reserver voting.CreditReserver, reservationTTL time.Duration) Option {
	return func(s *Store) { s.credit, s.reservationTTL = reserver, reservationTTL }
}

// New returns a Store backed by pool.
func New(pool *pgxpool.Pool, opts ...Option) *Store {
	s := &Store{pool: pool, idempotencyTTL: DefaultIdempotencyTTL, reservationTTL: 10 * time.Minute}
	for _, o := range opts {
		o(s)
	}
	return s
}

// Ping checks database connectivity.
func (s *Store) Ping(ctx context.Context) error { return s.pool.Ping(ctx) }

// CastVote accepts or rejects a vote. A nil error means the outcome has been committed (or
// was replayed from a committed record). On error the client may retry with the same key:
// either nothing was recorded, or a pending paid attempt is resumed.
func (s *Store) CastVote(ctx context.Context, cmd voting.CastVoteCommand) (voting.CastResult, error) {
	if err := cmd.Validate(); err != nil {
		return voting.CastResult{}, err
	}
	if cmd.VoteType == voting.VotePaid {
		return s.castPaidVote(ctx, cmd)
	}
	var result voting.CastResult
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{IsoLevel: pgx.ReadCommitted}, func(tx pgx.Tx) error {
		var err error
		result, err = s.castFreeVote(ctx, tx, cmd)
		return err
	})
	if err != nil {
		return voting.CastResult{}, err
	}
	return result, nil
}

func (s *Store) castFreeVote(ctx context.Context, tx pgx.Tx, cmd voting.CastVoteCommand) (voting.CastResult, error) {
	now, err := txNow(ctx, tx)
	if err != nil {
		return voting.CastResult{}, err
	}
	claimed, err := s.claimIdempotencyKey(ctx, tx, cmd, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !claimed {
		rec, err := readIdempotency(ctx, tx, cmd)
		if err != nil {
			return voting.CastResult{}, err
		}
		if rec.status != "COMPLETED" {
			return voting.CastResult{}, fmt.Errorf("idempotency record in unexpected state %q", rec.status)
		}
		return rec.replay(ctx, tx)
	}

	campaign, candidate, err := loadCampaignAndCandidate(ctx, tx, cmd.CampaignID, cmd.CandidateID)
	if err != nil {
		return voting.CastResult{}, err
	}
	decision, err := voting.Decide(campaign, candidate, cmd, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if decision.Rejection != "" {
		return completeRejected(ctx, tx, cmd, decision.Rejection)
	}
	// Quota claims run inside a savepoint: if a later claim fails, earlier claims are undone
	// while the idempotency record survives to store the rejection.
	ok, err := claimQuotas(ctx, tx, cmd, decision.Claims, now)
	if err != nil {
		return voting.CastResult{}, err
	}
	if !ok {
		return completeRejected(ctx, tx, cmd, voting.RejectQuotaExceeded)
	}

	vote := newVote(cmd, campaign, decision, now)
	if err := insertAcceptedVote(ctx, tx, vote, 0); err != nil {
		return voting.CastResult{}, err
	}
	if err := completeAccepted(ctx, tx, cmd, vote.VoteID); err != nil {
		return voting.CastResult{}, err
	}
	return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote}, nil
}

// txNow returns the transaction timestamp: the single clock for window checks, quota periods
// and accepted_at (ADR-0005).
func txNow(ctx context.Context, tx pgx.Tx) (time.Time, error) {
	var now time.Time
	if err := tx.QueryRow(ctx, `SELECT now()`).Scan(&now); err != nil {
		return time.Time{}, fmt.Errorf("read transaction time: %w", err)
	}
	return now.UTC(), nil
}

func newVote(cmd voting.CastVoteCommand, campaign voting.CampaignSnapshot, d voting.Decision, now time.Time) voting.Vote {
	return voting.Vote{
		VoteID:                  uuid.Must(uuid.NewV7()),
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

// claimIdempotencyKey inserts an IN_PROGRESS record. A concurrent transaction holding the same
// key makes this INSERT wait until it commits (→ false, replay) or aborts (→ true).
func (s *Store) claimIdempotencyKey(ctx context.Context, tx pgx.Tx, cmd voting.CastVoteCommand, now time.Time) (bool, error) {
	tag, err := tx.Exec(ctx, `
		INSERT INTO voting.idempotency_record
		    (actor_id, campaign_id, operation, idempotency_key, request_fingerprint, status, created_at, expires_at)
		VALUES ($1, $2, $3, $4, $5, 'IN_PROGRESS', $6, $7)
		ON CONFLICT DO NOTHING`,
		cmd.ActorID, cmd.CampaignID, voting.OperationCastVote, cmd.IdempotencyKey, cmd.Fingerprint(),
		now, now.Add(s.idempotencyTTL))
	if err != nil {
		return false, fmt.Errorf("claim idempotency key: %w", err)
	}
	return tag.RowsAffected() == 1, nil
}

type idempotencyRecord struct {
	status        string
	outcome       *string
	rejectionCode *string
	voteID        *uuid.UUID
	attemptID     *uuid.UUID
}

// readIdempotency loads the committed record for cmd's key and verifies the fingerprint.
func readIdempotency(ctx context.Context, tx pgx.Tx, cmd voting.CastVoteCommand) (idempotencyRecord, error) {
	var rec idempotencyRecord
	var fingerprint []byte
	err := tx.QueryRow(ctx, `
		SELECT request_fingerprint, status, outcome, rejection_code, vote_id, attempt_id
		  FROM voting.idempotency_record
		 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
		cmd.ActorID, cmd.CampaignID, voting.OperationCastVote, cmd.IdempotencyKey,
	).Scan(&fingerprint, &rec.status, &rec.outcome, &rec.rejectionCode, &rec.voteID, &rec.attemptID)
	if errors.Is(err, pgx.ErrNoRows) {
		// Expired record deleted between the conflict and this read; safe for the client to retry.
		return rec, errors.New("idempotency record disappeared during replay")
	}
	if err != nil {
		return rec, fmt.Errorf("read idempotency record: %w", err)
	}
	if string(fingerprint) != string(cmd.Fingerprint()) {
		return rec, voting.ErrIdempotencyKeyReused
	}
	return rec, nil
}

// replay rebuilds the original result of a COMPLETED record.
func (r idempotencyRecord) replay(ctx context.Context, tx pgx.Tx) (voting.CastResult, error) {
	if r.outcome == nil {
		return voting.CastResult{}, errors.New("completed idempotency record without outcome")
	}
	switch voting.Outcome(*r.outcome) {
	case voting.OutcomeAccepted:
		vote, err := loadVote(ctx, tx, *r.voteID)
		if err != nil {
			return voting.CastResult{}, err
		}
		return voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote, Replayed: true}, nil
	case voting.OutcomeRejected:
		return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: voting.RejectionCode(*r.rejectionCode), Replayed: true}, nil
	}
	return voting.CastResult{}, fmt.Errorf("unknown stored outcome %q", *r.outcome)
}

func completeAccepted(ctx context.Context, tx pgx.Tx, cmd voting.CastVoteCommand, voteID uuid.UUID) error {
	if _, err := tx.Exec(ctx, `
		UPDATE voting.idempotency_record
		   SET status = 'COMPLETED', outcome = 'ACCEPTED', vote_id = $5
		 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
		cmd.ActorID, cmd.CampaignID, voting.OperationCastVote, cmd.IdempotencyKey, voteID); err != nil {
		return fmt.Errorf("complete idempotency record: %w", err)
	}
	return nil
}

func completeRejected(ctx context.Context, tx pgx.Tx, cmd voting.CastVoteCommand, code voting.RejectionCode) (voting.CastResult, error) {
	if err := storeRejection(ctx, tx, cmd.ActorID, cmd.CampaignID, cmd.IdempotencyKey, code); err != nil {
		return voting.CastResult{}, err
	}
	return voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: code}, nil
}

func storeRejection(ctx context.Context, tx pgx.Tx, actorID string, campaignID uuid.UUID, key string, code voting.RejectionCode) error {
	if _, err := tx.Exec(ctx, `
		UPDATE voting.idempotency_record
		   SET status = 'COMPLETED', outcome = 'REJECTED', rejection_code = $5
		 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
		actorID, campaignID, voting.OperationCastVote, key, string(code)); err != nil {
		return fmt.Errorf("store rejection: %w", err)
	}
	return nil
}

// claimQuotas atomically consumes every claim or none. It reports false if any limit would
// be exceeded.
func claimQuotas(ctx context.Context, tx pgx.Tx, cmd voting.CastVoteCommand, claims []voting.QuotaClaim, now time.Time) (bool, error) {
	if len(claims) == 0 {
		return true, nil
	}
	sp, err := tx.Begin(ctx) // SAVEPOINT
	if err != nil {
		return false, fmt.Errorf("begin quota savepoint: %w", err)
	}
	for _, c := range claims {
		var used int
		err := sp.QueryRow(ctx, `
			INSERT INTO voting.vote_quota_usage
			    (scope_key, period_start, scope_type, campaign_id, actor_id, used, updated_at)
			VALUES ($1, $2, $3, $4, $5, $6, $7)
			ON CONFLICT (scope_key, period_start) DO UPDATE
			   SET used = voting.vote_quota_usage.used + EXCLUDED.used,
			       updated_at = EXCLUDED.updated_at
			 WHERE voting.vote_quota_usage.used + EXCLUDED.used <= $8
			RETURNING used`,
			c.ScopeKey, c.PeriodStart, string(c.Scope), cmd.CampaignID, cmd.ActorID, c.Amount, now, c.Limit,
		).Scan(&used)
		if errors.Is(err, pgx.ErrNoRows) {
			if rbErr := sp.Rollback(ctx); rbErr != nil { // ROLLBACK TO SAVEPOINT
				return false, fmt.Errorf("rollback quota savepoint: %w", rbErr)
			}
			return false, nil
		}
		if err != nil {
			return false, fmt.Errorf("claim quota %s: %w", c.Scope, err)
		}
	}
	if err := sp.Commit(ctx); err != nil { // RELEASE SAVEPOINT
		return false, fmt.Errorf("release quota savepoint: %w", err)
	}
	return true, nil
}

// insertAcceptedVote writes the vote, its ledger entry and the VoteAccepted outbox event.
// creditAmount is the captured amount for paid votes (0 for free votes).
func insertAcceptedVote(ctx context.Context, tx pgx.Tx, v voting.Vote, creditAmount int64) error {
	if _, err := tx.Exec(ctx, `
		INSERT INTO voting.vote
		    (vote_id, campaign_id, candidate_id, actor_id, vote_type, vote_count, points,
		     accepted_at, idempotency_key, campaign_snapshot_version, rule_set_version,
		     attempt_id, credit_reservation_id)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)`,
		v.VoteID, v.CampaignID, v.CandidateID, v.ActorID, string(v.VoteType), v.VoteCount, v.Points,
		v.AcceptedAt, v.IdempotencyKey, v.CampaignSnapshotVersion, v.RuleSetVersion,
		v.AttemptID, v.CreditReservationID); err != nil {
		return fmt.Errorf("insert vote: %w", err)
	}

	var entryID int64
	if err := tx.QueryRow(ctx, `
		INSERT INTO voting.vote_ledger_entry (vote_id, campaign_id, candidate_id, entry_type, points_delta, created_at)
		VALUES ($1, $2, $3, 'VOTE_ACCEPTED', $4, $5)
		RETURNING entry_id`,
		v.VoteID, v.CampaignID, v.CandidateID, v.Points, v.AcceptedAt).Scan(&entryID); err != nil {
		return fmt.Errorf("insert ledger entry: %w", err)
	}

	return insertOutbox(ctx, tx, events.TypeVoteAccepted, "vote", v.VoteID.String(), v.CandidateID.String(),
		events.VoteAcceptedV1{
			VoteID: v.VoteID, CampaignID: v.CampaignID, CandidateID: v.CandidateID, ActorID: v.ActorID,
			VoteType: string(v.VoteType), VoteCount: v.VoteCount, Points: v.Points, AcceptedAt: v.AcceptedAt,
			LedgerEntryID: entryID, CampaignSnapshotVersion: v.CampaignSnapshotVersion, RuleSetVersion: v.RuleSetVersion,
			AttemptID: v.AttemptID, ReservationID: v.CreditReservationID, CreditAmount: creditAmount,
		}, v.AcceptedAt)
}

func insertOutbox(ctx context.Context, tx pgx.Tx, eventType, aggregateType, aggregateID, partitionKey string, payload any, at time.Time) error {
	body, err := json.Marshal(payload)
	if err != nil {
		return fmt.Errorf("marshal %s: %w", eventType, err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO voting.outbox_event
		    (event_id, event_type, schema_version, aggregate_type, aggregate_id, partition_key, payload, occurred_at)
		VALUES ($1, $2, 1, $3, $4, $5, $6, $7)`,
		uuid.Must(uuid.NewV7()), eventType, aggregateType, aggregateID, partitionKey, body, at); err != nil {
		return fmt.Errorf("insert outbox event %s: %w", eventType, err)
	}
	return nil
}

// loadCampaignAndCandidate reads both snapshots in ONE statement. Under READ COMMITTED each
// statement sees its own snapshot, so two separate reads could observe campaign version N and
// candidate rows from version N+1 if ApplyCampaignSnapshot commits in between.
func loadCampaignAndCandidate(ctx context.Context, tx pgx.Tx, campaignID, candidateID uuid.UUID) (voting.CampaignSnapshot, voting.CandidateSnapshot, error) {
	c := voting.CampaignSnapshot{CampaignID: campaignID}
	cand := voting.CandidateSnapshot{CandidateID: candidateID}
	var status string
	var candidateStatus *string
	err := tx.QueryRow(ctx, `
		SELECT c.status, c.starts_at, c.ends_at, c.timezone, c.snapshot_version, c.rule_set_version, c.rules,
		       cs.status
		  FROM voting.campaign_snapshot c
		  LEFT JOIN voting.candidate_snapshot cs
		    ON cs.campaign_id = c.campaign_id AND cs.candidate_id = $2
		 WHERE c.campaign_id = $1`, campaignID, candidateID,
	).Scan(&status, &c.StartsAt, &c.EndsAt, &c.Timezone, &c.SnapshotVersion, &c.RuleSetVersion, &c.Rules, &candidateStatus)
	if errors.Is(err, pgx.ErrNoRows) {
		return c, cand, voting.ErrCampaignNotFound
	}
	if err != nil {
		return c, cand, fmt.Errorf("load campaign snapshot: %w", err)
	}
	if candidateStatus == nil {
		return c, cand, voting.ErrCandidateNotFound
	}
	c.Status = voting.CampaignStatus(status)
	cand.Status = voting.CandidateStatus(*candidateStatus)
	return c, cand, nil
}

const voteColumns = `vote_id, campaign_id, candidate_id, actor_id, vote_type, vote_count, points,
	accepted_at, idempotency_key, campaign_snapshot_version, rule_set_version, attempt_id, credit_reservation_id`

func scanVote(row pgx.Row) (voting.Vote, error) {
	var v voting.Vote
	var voteType string
	err := row.Scan(&v.VoteID, &v.CampaignID, &v.CandidateID, &v.ActorID, &voteType, &v.VoteCount, &v.Points,
		&v.AcceptedAt, &v.IdempotencyKey, &v.CampaignSnapshotVersion, &v.RuleSetVersion, &v.AttemptID, &v.CreditReservationID)
	v.VoteType = voting.VoteType(voteType)
	v.AcceptedAt = v.AcceptedAt.UTC()
	return v, err
}

func loadVote(ctx context.Context, q pgx.Tx, id uuid.UUID) (voting.Vote, error) {
	v, err := scanVote(q.QueryRow(ctx, `SELECT `+voteColumns+` FROM voting.vote WHERE vote_id = $1`, id))
	if err != nil {
		return v, fmt.Errorf("load vote %s: %w", id, err)
	}
	return v, nil
}
