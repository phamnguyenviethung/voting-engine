package pgstore

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/voting"
)

// CampaignNames reads the display names of a campaign and its candidates, and the withdrawn candidates, from the snapshot. An unknown campaign is
// voting.ErrCampaignNotFound.
func (s *Store) CampaignNames(ctx context.Context, campaignID uuid.UUID) (voting.CampaignNames, error) {
	var name *string
	err := s.pool.QueryRow(ctx, `SELECT name FROM voting.campaign_snapshot WHERE campaign_id = $1`, campaignID).Scan(&name)
	if errors.Is(err, pgx.ErrNoRows) {
		return voting.CampaignNames{}, voting.ErrCampaignNotFound
	}
	if err != nil {
		return voting.CampaignNames{}, fmt.Errorf("read campaign name: %w", err)
	}
	out := voting.CampaignNames{Candidates: map[uuid.UUID]string{}}
	if name != nil {
		out.Name = *name
	}
	rows, err := s.pool.Query(ctx, `SELECT candidate_id, name, status = 'WITHDRAWN' FROM voting.candidate_snapshot WHERE campaign_id = $1`, campaignID)
	if err != nil {
		return voting.CampaignNames{}, fmt.Errorf("read candidate names: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var id uuid.UUID
		var n *string
		var withdrawn bool
		if err := rows.Scan(&id, &n, &withdrawn); err != nil {
			return voting.CampaignNames{}, fmt.Errorf("scan candidate name: %w", err)
		}
		if n != nil {
			out.Candidates[id] = *n
		}
		if withdrawn {
			out.Withdrawn = append(out.Withdrawn, id)
		}
	}
	return out, rows.Err()
}

// ActorQuota reads what actorID has used in the current quota period of the campaign and what is left. The snapshot, the
// candidates and the counters are read in one repeatable-read transaction, and the period is decided by the database
// clock, like the vote itself. It changes nothing.
func (s *Store) ActorQuota(ctx context.Context, campaignID uuid.UUID, actorID string) (voting.QuotaView, error) {
	var view voting.QuotaView
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly}, func(tx pgx.Tx) error {
		c := voting.CampaignSnapshot{CampaignID: campaignID}
		var status string
		var now time.Time
		var blocked bool
		err := tx.QueryRow(ctx, `
			SELECT status, starts_at, ends_at, timezone, snapshot_version, rule_set_version, rules, now(),
			       EXISTS (SELECT 1 FROM voting.campaign_actor_block WHERE campaign_id = $1 AND actor_id = $2)
			  FROM voting.campaign_snapshot WHERE campaign_id = $1`, campaignID, actorID,
		).Scan(&status, &c.StartsAt, &c.EndsAt, &c.Timezone, &c.SnapshotVersion, &c.RuleSetVersion, &c.Rules, &now, &blocked)
		if errors.Is(err, pgx.ErrNoRows) {
			return voting.ErrCampaignNotFound
		}
		if err != nil {
			return fmt.Errorf("load campaign snapshot: %w", err)
		}
		c.Status = voting.CampaignStatus(status)
		now = now.UTC()

		rows, err := tx.Query(ctx, `SELECT candidate_id, status FROM voting.candidate_snapshot WHERE campaign_id = $1 ORDER BY candidate_id`, campaignID)
		if err != nil {
			return fmt.Errorf("load candidates: %w", err)
		}
		candidates, err := pgx.CollectRows(rows, func(r pgx.CollectableRow) (voting.CandidateSnapshot, error) {
			var cand voting.CandidateSnapshot
			var st string
			err := r.Scan(&cand.CandidateID, &st)
			cand.Status = voting.CandidateStatus(st)
			return cand, err
		})
		if err != nil {
			return fmt.Errorf("read candidates: %w", err)
		}

		start, err := voting.QuotaPeriodStart(c, now)
		if err != nil {
			return err
		}
		usageRows, err := tx.Query(ctx, `SELECT scope_key, used FROM voting.vote_quota_usage WHERE period_start = $1 AND scope_key = ANY($2)`,
			start, c.QuotaScopeKeys(actorID, candidates))
		if err != nil {
			return fmt.Errorf("read quota usage: %w", err)
		}
		usage := map[string]int{}
		for usageRows.Next() {
			var key string
			var used int
			if err := usageRows.Scan(&key, &used); err != nil {
				usageRows.Close()
				return fmt.Errorf("scan quota usage: %w", err)
			}
			usage[key] = used
		}
		usageRows.Close()
		if err := usageRows.Err(); err != nil {
			return fmt.Errorf("read quota usage: %w", err)
		}
		view, err = c.QuotaView(actorID, candidates, usage, now)
		view.Blocked = blocked
		return err
	})
	return view, err
}
