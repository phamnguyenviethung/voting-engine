package pgstore

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/voting"
)

// ApplyCampaignSnapshot stores a campaign snapshot if it is newer than the stored one.
// It reports whether the snapshot was applied; stale or duplicate versions are ignored, which
// makes the operation safe for at-least-once, out-of-order delivery (Phase 3 consumer).
func (s *Store) ApplyCampaignSnapshot(ctx context.Context, snap voting.CampaignSnapshot) (bool, error) {
	if err := snap.Validate(); err != nil {
		return false, &voting.ValidationError{Reason: err.Error()}
	}
	applied := false
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		tag, err := tx.Exec(ctx, `
			INSERT INTO voting.campaign_snapshot
			    (campaign_id, status, starts_at, ends_at, timezone, snapshot_version, rule_set_version, rules, name, updated_at,
			     finalized_seen_at)
			VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, now(), CASE WHEN $2::text = 'FINALIZED' THEN now() END)
			ON CONFLICT (campaign_id) DO UPDATE
			   SET status = EXCLUDED.status,
			       starts_at = EXCLUDED.starts_at,
			       ends_at = EXCLUDED.ends_at,
			       timezone = EXCLUDED.timezone,
			       snapshot_version = EXCLUDED.snapshot_version,
			       rule_set_version = EXCLUDED.rule_set_version,
			       rules = EXCLUDED.rules,
			       name = EXCLUDED.name,
			       updated_at = EXCLUDED.updated_at,
			       finalized_seen_at = coalesce(voting.campaign_snapshot.finalized_seen_at, EXCLUDED.finalized_seen_at)
			 WHERE voting.campaign_snapshot.snapshot_version < EXCLUDED.snapshot_version`,
			snap.CampaignID, string(snap.Status), snap.StartsAt, snap.EndsAt, snap.Timezone,
			snap.SnapshotVersion, snap.RuleSetVersion, snap.Rules, nullable(snap.Name))
		if err != nil {
			return fmt.Errorf("upsert campaign snapshot: %w", err)
		}
		if tag.RowsAffected() == 0 {
			return nil // stale version
		}
		applied = true

		if _, err := tx.Exec(ctx, `DELETE FROM voting.candidate_snapshot WHERE campaign_id = $1`, snap.CampaignID); err != nil {
			return fmt.Errorf("clear candidates: %w", err)
		}
		rows := make([][]any, 0, len(snap.Candidates))
		for _, c := range snap.Candidates {
			rows = append(rows, []any{snap.CampaignID, c.CandidateID, string(c.Status), nullable(c.Name)})
		}
		if _, err := tx.CopyFrom(ctx, pgx.Identifier{"voting", "candidate_snapshot"},
			[]string{"campaign_id", "candidate_id", "status", "name"}, pgx.CopyFromRows(rows)); err != nil {
			return fmt.Errorf("insert candidates: %w", err)
		}
		return nil
	})
	return applied, err
}

// nullable stores an unnamed snapshot (one that predates names, or a development seed) as NULL.
func nullable(s string) *string {
	if s == "" {
		return nil
	}
	return &s
}
