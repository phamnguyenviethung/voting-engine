package pgstore

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
)

// txRepo implements app.Tx on one pgx transaction.
type txRepo struct{ tx pgx.Tx }

var _ app.Tx = txRepo{}

func (r txRepo) Now(ctx context.Context) (time.Time, error) { return txNow(ctx, r.tx) }

func (r txRepo) AppendOutbox(ctx context.Context, e app.OutboxEvent) error {
	return insertOutbox(ctx, r.tx, e)
}

// ---- idempotency (ADR-0003) ---------------------------------------------------------------

func (r txRepo) ClaimIdempotencyKey(ctx context.Context, s voting.IdempotencyScope, fingerprint []byte, now, expiresAt time.Time) (bool, error) {
	tag, err := r.tx.Exec(ctx, `
		INSERT INTO voting.idempotency_record
		    (actor_id, campaign_id, operation, idempotency_key, request_fingerprint, status, created_at, expires_at)
		VALUES ($1, $2, $3, $4, $5, 'IN_PROGRESS', $6, $7)
		ON CONFLICT DO NOTHING`,
		s.ActorID, s.CampaignID, voting.OperationCastVote, s.Key, fingerprint, now, expiresAt)
	if err != nil {
		return false, fmt.Errorf("claim idempotency key: %w", err)
	}
	return tag.RowsAffected() == 1, nil
}

func (r txRepo) ReadIdempotency(ctx context.Context, s voting.IdempotencyScope) (app.IdempotencyRecord, error) {
	var rec app.IdempotencyRecord
	var status string
	var outcome, rejection *string
	err := r.tx.QueryRow(ctx, `
		SELECT request_fingerprint, status, outcome, rejection_code, vote_id, attempt_id
		  FROM voting.idempotency_record
		 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
		s.ActorID, s.CampaignID, voting.OperationCastVote, s.Key,
	).Scan(&rec.Fingerprint, &status, &outcome, &rejection, &rec.VoteID, &rec.AttemptID)
	if errors.Is(err, pgx.ErrNoRows) {
		return rec, app.ErrIdempotencyRecordGone
	}
	if err != nil {
		return rec, fmt.Errorf("read idempotency record: %w", err)
	}
	rec.Status = app.IdempotencyStatus(status)
	if outcome != nil {
		o := voting.Outcome(*outcome)
		rec.Outcome = &o
	}
	if rejection != nil {
		c := voting.RejectionCode(*rejection)
		rec.RejectionCode = &c
	}
	return rec, nil
}

func (r txRepo) CompleteAccepted(ctx context.Context, s voting.IdempotencyScope, voteID uuid.UUID) error {
	if _, err := r.tx.Exec(ctx, `
		UPDATE voting.idempotency_record
		   SET status = 'COMPLETED', outcome = 'ACCEPTED', vote_id = $5
		 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
		s.ActorID, s.CampaignID, voting.OperationCastVote, s.Key, voteID); err != nil {
		return fmt.Errorf("complete idempotency record: %w", err)
	}
	return nil
}

func (r txRepo) CompleteRejected(ctx context.Context, s voting.IdempotencyScope, code voting.RejectionCode) error {
	if _, err := r.tx.Exec(ctx, `
		UPDATE voting.idempotency_record
		   SET status = 'COMPLETED', outcome = 'REJECTED', rejection_code = $5
		 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
		s.ActorID, s.CampaignID, voting.OperationCastVote, s.Key, string(code)); err != nil {
		return fmt.Errorf("store rejection: %w", err)
	}
	return nil
}

func (r txRepo) MarkIdempotencyPending(ctx context.Context, s voting.IdempotencyScope, attemptID uuid.UUID) error {
	if _, err := r.tx.Exec(ctx, `
		UPDATE voting.idempotency_record SET status = 'PENDING', attempt_id = $5
		 WHERE actor_id = $1 AND campaign_id = $2 AND operation = $3 AND idempotency_key = $4`,
		s.ActorID, s.CampaignID, voting.OperationCastVote, s.Key, attemptID); err != nil {
		return fmt.Errorf("mark idempotency pending: %w", err)
	}
	return nil
}

// ---- campaign snapshot, quota, votes -------------------------------------------------------

// LoadCampaignAndCandidate reads both snapshots in ONE statement. Under READ COMMITTED each
// statement sees its own snapshot, so two separate reads could observe campaign version N and
// candidate rows from version N+1 if ApplyCampaignSnapshot commits in between.
func (r txRepo) LoadCampaignAndCandidate(ctx context.Context, campaignID, candidateID uuid.UUID) (voting.CampaignSnapshot, voting.CandidateSnapshot, error) {
	c := voting.CampaignSnapshot{CampaignID: campaignID}
	cand := voting.CandidateSnapshot{CandidateID: candidateID}
	var status string
	var candidateStatus *string
	err := r.tx.QueryRow(ctx, `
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

// ClaimQuotas runs the claims inside a savepoint: each claim is a conditional upsert (ADR-0004)
// and if any fails, ROLLBACK TO SAVEPOINT undoes the earlier ones while the enclosing
// transaction (and its idempotency record) survives.
func (r txRepo) ClaimQuotas(ctx context.Context, actorID string, campaignID uuid.UUID, claims []voting.QuotaClaim, now time.Time) (bool, error) {
	if len(claims) == 0 {
		return true, nil
	}
	sp, err := r.tx.Begin(ctx) // SAVEPOINT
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
			c.ScopeKey, c.PeriodStart, string(c.Scope), campaignID, actorID, c.Amount, now, c.Limit,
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

func (r txRepo) InsertVote(ctx context.Context, v voting.Vote) (int64, error) {
	if _, err := r.tx.Exec(ctx, `
		INSERT INTO voting.vote
		    (vote_id, campaign_id, candidate_id, actor_id, vote_type, vote_count, points,
		     accepted_at, idempotency_key, campaign_snapshot_version, rule_set_version,
		     attempt_id, credit_reservation_id)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)`,
		v.VoteID, v.CampaignID, v.CandidateID, v.ActorID, string(v.VoteType), v.VoteCount, v.Points,
		v.AcceptedAt, v.IdempotencyKey, v.CampaignSnapshotVersion, v.RuleSetVersion,
		v.AttemptID, v.CreditReservationID); err != nil {
		return 0, fmt.Errorf("insert vote: %w", err)
	}
	var entryID int64
	if err := r.tx.QueryRow(ctx, `
		INSERT INTO voting.vote_ledger_entry (vote_id, campaign_id, candidate_id, entry_type, points_delta, created_at)
		VALUES ($1, $2, $3, 'VOTE_ACCEPTED', $4, $5)
		RETURNING entry_id`,
		v.VoteID, v.CampaignID, v.CandidateID, v.Points, v.AcceptedAt).Scan(&entryID); err != nil {
		return 0, fmt.Errorf("insert ledger entry: %w", err)
	}
	return entryID, nil
}

func (r txRepo) LoadVote(ctx context.Context, id uuid.UUID) (voting.Vote, error) {
	return loadVote(ctx, r.tx, id)
}
