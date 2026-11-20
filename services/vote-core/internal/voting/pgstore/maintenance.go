package pgstore

import (
	"context"
	"fmt"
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
