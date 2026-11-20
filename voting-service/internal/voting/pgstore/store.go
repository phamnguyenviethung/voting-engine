// Package pgstore is the PostgreSQL adapter of Voting Core. It implements the transactional
// ports of the app package (app.TxRunner / app.Tx) with plain SQL and no business decisions,
// plus the set-based read and maintenance operations that are inherently SQL: snapshot
// replication, vote history, finalization and corrections.
//
// A vote is accepted in a single transaction (ADR-0002) that writes the idempotency record
// (ADR-0003), quota counters (ADR-0004), the vote, its ledger entry and the outbox event
// (ADR-0007); the orchestration lives in package app.
package pgstore

import (
	"context"
	"encoding/json"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
)

// Store is the PostgreSQL adapter.
type Store struct {
	pool *pgxpool.Pool
}

// New returns a Store backed by pool.
func New(pool *pgxpool.Pool) *Store {
	return &Store{pool: pool}
}

// Ping checks database connectivity.
func (s *Store) Ping(ctx context.Context) error { return s.pool.Ping(ctx) }

// InTx implements app.TxRunner: fn runs in one READ COMMITTED transaction.
func (s *Store) InTx(ctx context.Context, fn func(app.Tx) error) error {
	return pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{IsoLevel: pgx.ReadCommitted}, func(tx pgx.Tx) error {
		return fn(txRepo{tx: tx})
	})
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

func insertOutbox(ctx context.Context, tx pgx.Tx, e app.OutboxEvent) error {
	body, err := json.Marshal(e.Payload)
	if err != nil {
		return fmt.Errorf("marshal %s: %w", e.Type, err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO voting.outbox_event
		    (event_id, event_type, schema_version, aggregate_type, aggregate_id, partition_key, payload, occurred_at)
		VALUES ($1, $2, 1, $3, $4, $5, $6, $7)`,
		uuid.Must(uuid.NewV7()), e.Type, e.AggregateType, e.AggregateID, e.PartitionKey, body, e.OccurredAt); err != nil {
		return fmt.Errorf("insert outbox event %s: %w", e.Type, err)
	}
	return nil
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
