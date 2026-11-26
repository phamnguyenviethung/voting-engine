package pgstore

import (
	"context"
	"fmt"
	"time"
)

// DeleteExpiredIdempotencyRecords removes idempotency records past their retention, in batches
// of at most batchSize rows per transaction so the job never holds many locks at once. It
// returns the number of rows deleted. After deletion the key may be reused as a new attempt;
// the vote itself keeps its idempotency_key for audit.
func (s *Store) DeleteExpiredIdempotencyRecords(ctx context.Context, batchSize int) (int64, error) {
	if batchSize < 1 {
		return 0, fmt.Errorf("batch size must be positive")
	}
	var total int64
	for {
		tag, err := s.pool.Exec(ctx, `
			DELETE FROM voting.idempotency_record
			 WHERE (actor_id, campaign_id, operation, idempotency_key) IN (
			       SELECT actor_id, campaign_id, operation, idempotency_key
			         FROM voting.idempotency_record
			        WHERE expires_at < now()
			        ORDER BY expires_at
			        LIMIT $1
			          FOR UPDATE SKIP LOCKED)`, batchSize)
		if err != nil {
			return total, fmt.Errorf("delete expired idempotency records: %w", err)
		}
		total += tag.RowsAffected()
		if tag.RowsAffected() < int64(batchSize) {
			return total, nil
		}
		if err := ctx.Err(); err != nil {
			return total, err
		}
	}
}

// DeletePublishedOutboxEvents removes outbox rows that were published more than retention ago, in batches of at most
// batchSize rows per transaction. Rows still waiting for the relay are never touched. Kafka holds the published
// events, so nothing needs the row again; the retention only has to outlast an operator's wish to inspect it.
func (s *Store) DeletePublishedOutboxEvents(ctx context.Context, retention time.Duration, batchSize int) (int64, error) {
	if batchSize < 1 {
		return 0, fmt.Errorf("batch size must be positive")
	}
	if retention <= 0 {
		return 0, fmt.Errorf("retention must be positive")
	}
	var total int64
	for {
		tag, err := s.pool.Exec(ctx, `
			DELETE FROM voting.outbox_event
			 WHERE id IN (
			       SELECT id FROM voting.outbox_event
			        WHERE published_at IS NOT NULL AND published_at < now() - make_interval(secs => $1)
			        ORDER BY published_at
			        LIMIT $2
			          FOR UPDATE SKIP LOCKED)`, retention.Seconds(), batchSize)
		if err != nil {
			return total, fmt.Errorf("delete published outbox events: %w", err)
		}
		total += tag.RowsAffected()
		if tag.RowsAffected() < int64(batchSize) {
			return total, nil
		}
		if err := ctx.Err(); err != nil {
			return total, err
		}
	}
}
