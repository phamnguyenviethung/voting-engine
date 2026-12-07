package pgstore

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
)

// AwaitingReviewClearance lists the FINALIZED campaigns whose review period has passed and whose latest final tally
// version has not been cleared yet.
func (s *Store) AwaitingReviewClearance(ctx context.Context) ([]uuid.UUID, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT c.campaign_id
		  FROM voting.campaign_snapshot c
		  JOIN LATERAL (SELECT max(tally_version) AS tally_version FROM voting.final_tally_run r
		                 WHERE r.campaign_id = c.campaign_id) latest ON latest.tally_version IS NOT NULL
		 WHERE c.status = $1
		   AND (c.rules ->> 'review_period_seconds')::int > 0
		   AND c.finalized_seen_at + make_interval(secs => (c.rules ->> 'review_period_seconds')::int) <= now()
		   AND NOT EXISTS (SELECT 1 FROM voting.review_clearance x
		                    WHERE x.campaign_id = c.campaign_id AND x.tally_version = latest.tally_version)
		 ORDER BY c.campaign_id`, string(voting.CampaignFinalized))
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowTo[uuid.UUID])
}

// ClearReview records that the integrity review of the latest final tally version is complete and announces it.
// It returns that version and whether this call cleared it (false: already cleared). The caller decides that nothing
// blocks the result; the lock shared with finalization and invalidation keeps the version from changing meanwhile.
func (s *Store) ClearReview(ctx context.Context, campaignID uuid.UUID) (int, bool, error) {
	version, cleared := 0, false
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock($1, hashtext($2::text))`, finalizeLockNamespace, campaignID); err != nil {
			return err
		}
		latest, err := loadFinalTally(ctx, tx, campaignID, 0)
		if err != nil {
			return err
		}
		version = latest.TallyVersion
		var at time.Time
		err = tx.QueryRow(ctx, `
			INSERT INTO voting.review_clearance (campaign_id, tally_version, cleared_at) VALUES ($1, $2, now())
			ON CONFLICT (campaign_id, tally_version) DO NOTHING
			RETURNING cleared_at`, campaignID, version).Scan(&at)
		if errors.Is(err, pgx.ErrNoRows) {
			return nil
		}
		if err != nil {
			return fmt.Errorf("insert review clearance: %w", err)
		}
		cleared = true
		return insertOutbox(ctx, tx, app.OutboxEvent{
			Type: events.TypeReviewCleared, AggregateType: "campaign", AggregateID: campaignID.String(),
			PartitionKey: campaignID.String(), OccurredAt: at,
			Payload: events.ReviewClearedV1{CampaignID: campaignID, TallyVersion: version, ClearedAt: at.UTC()},
		})
	})
	return version, cleared, err
}
