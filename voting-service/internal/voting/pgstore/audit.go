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

// FrozenRanking returns the public ranking while the campaign's ranking is frozen: the ledger as it stood
// at the freeze instant. It is computed once, by the first read after the closing barrier of that instant, and stored
// append-only; concurrent first reads serialize on the run's primary key and compute it once. Before the barrier it
// answers ErrFreezePending; outside the freeze (no freeze rule, before the instant, or once the result is official)
// ErrRankingNotFrozen. The stored ranking keeps every candidate; one withdrawn since then is left out on read and the
// others move up. Every decision uses the database clock, like vote acceptance.
func (s *Store) FrozenRanking(ctx context.Context, campaignID uuid.UUID, limit int) (voting.FrozenRanking, error) {
	out := voting.FrozenRanking{CampaignID: campaignID}
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		snap := voting.CampaignSnapshot{CampaignID: campaignID}
		var status string
		var now time.Time
		var hasTally bool
		err := tx.QueryRow(ctx, `
			SELECT status, ends_at, rules, now(), EXISTS (SELECT 1 FROM voting.final_tally_run WHERE campaign_id = $1)
			  FROM voting.campaign_snapshot WHERE campaign_id = $1`,
			campaignID).Scan(&status, &snap.EndsAt, &snap.Rules, &now, &hasTally)
		if errors.Is(err, pgx.ErrNoRows) {
			return voting.ErrRankingNotFrozen
		}
		if err != nil {
			return fmt.Errorf("load campaign snapshot: %w", err)
		}
		snap.Status = voting.CampaignStatus(status)
		frozenAt, freezes := snap.RankingFreezeAt()
		switch {
		case !freezes || now.Before(frozenAt) || (hasTally && snap.ResultOfficial()):
			return voting.ErrRankingNotFrozen
		case now.Before(frozenAt.Add(voting.FreezeBarrier)):
			return voting.ErrFreezePending
		}
		out.FrozenAt = frozenAt.UTC()

		// One statement: the run and its standings describe the same ledger state. ON CONFLICT makes the second
		// concurrent reader wait for the first and then insert nothing.
		if _, err := tx.Exec(ctx, `
			WITH run AS (
			    INSERT INTO voting.frozen_ranking_run (campaign_id, frozen_at, computed_at) VALUES ($1, $2, now())
			    ON CONFLICT (campaign_id, frozen_at) DO NOTHING
			    RETURNING campaign_id
			), totals AS (
			    SELECT l.candidate_id,
			           sum(l.points_delta)::bigint AS points,
			           sum(CASE l.entry_type WHEN 'VOTE_ACCEPTED' THEN v.vote_count ELSE -v.vote_count END)::bigint AS votes
			      FROM voting.vote_ledger_entry l JOIN voting.vote v ON v.vote_id = l.vote_id
			     WHERE l.campaign_id = $1 AND l.created_at < $2 AND EXISTS (SELECT 1 FROM run)
			     GROUP BY l.candidate_id
			)
			INSERT INTO voting.frozen_ranking (campaign_id, frozen_at, candidate_id, rank, points, vote_count)
			SELECT $1, $2, candidate_id, rank() OVER (ORDER BY points DESC), points, votes FROM totals`,
			campaignID, frozenAt); err != nil {
			return fmt.Errorf("compute frozen ranking: %w", err)
		}
		if err := tx.QueryRow(ctx, `SELECT computed_at FROM voting.frozen_ranking_run WHERE campaign_id = $1 AND frozen_at = $2`,
			campaignID, frozenAt).Scan(&out.ComputedAt); err != nil {
			return fmt.Errorf("read frozen ranking run: %w", err)
		}
		out.ComputedAt = out.ComputedAt.UTC()
		rows, err := tx.Query(ctx, `
			SELECT rank() OVER (ORDER BY f.points DESC) AS rnk, f.candidate_id, f.points, f.vote_count
			  FROM voting.frozen_ranking f
			 WHERE f.campaign_id = $1 AND f.frozen_at = $2
			   AND NOT EXISTS (SELECT 1 FROM voting.candidate_snapshot w
			                    WHERE w.campaign_id = $1 AND w.candidate_id = f.candidate_id AND w.status = 'WITHDRAWN')
			 ORDER BY rnk, f.candidate_id LIMIT $3`, campaignID, frozenAt, limit)
		if err != nil {
			return err
		}
		out.Standings, err = pgx.CollectRows(rows, func(r pgx.CollectableRow) (voting.FinalStanding, error) {
			var st voting.FinalStanding
			return st, r.Scan(&st.Rank, &st.CandidateID, &st.Points, &st.VoteCount)
		})
		return err
	})
	return out, err
}

// TallyVersions lists every final tally version of a campaign, oldest first, without standings.
func (s *Store) TallyVersions(ctx context.Context, campaignID uuid.UUID) ([]voting.TallyVersion, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT tally_version, ledger_watermark, entry_count, checksum, reason, computed_at
		  FROM voting.final_tally_run WHERE campaign_id = $1 ORDER BY tally_version`, campaignID)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (voting.TallyVersion, error) {
		var t voting.TallyVersion
		err := r.Scan(&t.TallyVersion, &t.LedgerWatermark, &t.EntryCount, &t.Checksum, &t.Reason, &t.ComputedAt)
		t.ComputedAt = t.ComputedAt.UTC()
		return t, err
	})
}

// Invalidations lists the invalidated votes of a campaign in ledger order, after ledger entry afterEntryID.
func (s *Store) Invalidations(ctx context.Context, campaignID uuid.UUID, afterEntryID int64, limit int) ([]voting.InvalidationRecord, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT entry_id, vote_id, candidate_id, points_delta, coalesce(reason, ''), coalesce(invalidated_by, ''), created_at
		  FROM voting.vote_ledger_entry
		 WHERE campaign_id = $1 AND entry_type = 'VOTE_INVALIDATED' AND entry_id > $2
		 ORDER BY entry_id LIMIT $3`, campaignID, afterEntryID, limit)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (voting.InvalidationRecord, error) {
		var rec voting.InvalidationRecord
		err := r.Scan(&rec.LedgerEntryID, &rec.VoteID, &rec.CandidateID, &rec.PointsDelta, &rec.Reason, &rec.InvalidatedBy, &rec.InvalidatedAt)
		rec.InvalidatedAt = rec.InvalidatedAt.UTC()
		return rec, err
	})
}
