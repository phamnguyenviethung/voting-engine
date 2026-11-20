package ranking

import (
	"context"
	"fmt"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
)

// RebuildResult summarizes a projection rebuild.
type RebuildResult struct {
	Entries    int64
	Candidates int64
}

// RebuildCampaign discards and recomputes a campaign's projection from the authoritative
// ledger.
//
// It holds the campaign's advisory lock exclusively, so no projector applies entries while
// the projection is replaced. Marking entries as applied and computing tallies happen in a
// single statement, i.e. from a single snapshot: under READ COMMITTED two statements could see
// different ledger contents, and an entry counted but not marked (or vice versa) would later
// be double counted (or lost) when its event arrives.
func (p *Projector) RebuildCampaign(ctx context.Context, campaignID uuid.UUID) (RebuildResult, error) {
	var res RebuildResult
	err := pgx.BeginTxFunc(ctx, p.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		if err := lockCampaigns(ctx, tx, map[uuid.UUID]bool{campaignID: true}, false); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `DELETE FROM ranking.applied_ledger_entry WHERE campaign_id = $1`, campaignID); err != nil {
			return fmt.Errorf("clear applied entries: %w", err)
		}
		if _, err := tx.Exec(ctx, `DELETE FROM ranking.candidate_tally WHERE campaign_id = $1`, campaignID); err != nil {
			return fmt.Errorf("clear tallies: %w", err)
		}
		return tx.QueryRow(ctx, `
			WITH src AS (
			    SELECT l.entry_id, l.campaign_id, l.candidate_id, l.points_delta::bigint AS points,
			           CASE l.entry_type WHEN 'VOTE_ACCEPTED' THEN v.vote_count ELSE -v.vote_count END::bigint AS votes
			      FROM voting.vote_ledger_entry l
			      JOIN voting.vote v ON v.vote_id = l.vote_id
			     WHERE l.campaign_id = $1
			), marked AS (
			    INSERT INTO ranking.applied_ledger_entry (entry_id, campaign_id)
			    SELECT entry_id, campaign_id FROM src
			    RETURNING 1
			), tallied AS (
			    INSERT INTO ranking.candidate_tally (campaign_id, candidate_id, points, vote_count, entries_applied, updated_at)
			    SELECT campaign_id, candidate_id, sum(points), sum(votes), count(*), now()
			      FROM src GROUP BY campaign_id, candidate_id
			    RETURNING 1
			)
			SELECT (SELECT count(*) FROM marked), (SELECT count(*) FROM tallied)`, campaignID,
		).Scan(&res.Entries, &res.Candidates)
	})
	if err != nil {
		return RebuildResult{}, fmt.Errorf("rebuild campaign %s: %w", campaignID, err)
	}
	if p.cache != nil {
		if _, err := p.WarmCache(ctx, campaignID); err != nil {
			p.log.Warn("ranking cache refresh after rebuild failed", "campaign", campaignID, "error", err)
		}
	}
	return res, nil
}

// LedgerCampaigns lists every campaign that has ledger entries.
func (p *Projector) LedgerCampaigns(ctx context.Context) ([]uuid.UUID, error) {
	rows, err := p.pool.Query(ctx, `SELECT DISTINCT campaign_id FROM voting.vote_ledger_entry ORDER BY 1`)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowTo[uuid.UUID])
}

// Drift is a candidate whose projected tally disagrees with the ledger entries it claims to
// have applied. Drift indicates a projection bug or manual tampering; lag does not.
type Drift struct {
	CandidateID     uuid.UUID
	ProjectedPoints int64
	ExpectedPoints  int64
	ProjectedVotes  int64
	ExpectedVotes   int64
}

// ReconcileReport compares a campaign's projection with the ledger.
type ReconcileReport struct {
	CampaignID uuid.UUID
	// UnappliedEntries counts ledger entries whose events have not been applied yet (lag).
	UnappliedEntries int64
	Drifts           []Drift
}

// Reconcile checks one campaign in a single statement (one consistent snapshot).
func (p *Projector) Reconcile(ctx context.Context, campaignID uuid.UUID) (ReconcileReport, error) {
	report := ReconcileReport{CampaignID: campaignID}
	rows, err := p.pool.Query(ctx, `
		WITH expected AS (
		    SELECT l.candidate_id,
		           sum(l.points_delta)::bigint AS points,
		           sum(CASE l.entry_type WHEN 'VOTE_ACCEPTED' THEN v.vote_count ELSE -v.vote_count END)::bigint AS votes
		      FROM voting.vote_ledger_entry l
		      JOIN voting.vote v ON v.vote_id = l.vote_id
		      JOIN ranking.applied_ledger_entry a ON a.entry_id = l.entry_id
		     WHERE l.campaign_id = $1
		     GROUP BY l.candidate_id
		), projected AS (
		    SELECT candidate_id, points, vote_count AS votes
		      FROM ranking.candidate_tally WHERE campaign_id = $1
		), unapplied AS (
		    SELECT count(*) AS n
		      FROM voting.vote_ledger_entry l
		     WHERE l.campaign_id = $1
		       AND NOT EXISTS (SELECT 1 FROM ranking.applied_ledger_entry a WHERE a.entry_id = l.entry_id)
		)
		SELECT (SELECT n FROM unapplied),
		       coalesce(e.candidate_id, p.candidate_id),
		       coalesce(p.points, 0), coalesce(e.points, 0),
		       coalesce(p.votes, 0), coalesce(e.votes, 0)
		  FROM expected e
		  FULL JOIN projected p ON p.candidate_id = e.candidate_id
		 WHERE e.candidate_id IS NULL OR p.candidate_id IS NULL
		    OR e.points <> p.points OR e.votes <> p.votes
		UNION ALL
		SELECT (SELECT n FROM unapplied), NULL, 0, 0, 0, 0`, campaignID)
	if err != nil {
		return report, fmt.Errorf("reconcile %s: %w", campaignID, err)
	}
	defer rows.Close()
	for rows.Next() {
		var d Drift
		var candidate *uuid.UUID
		if err := rows.Scan(&report.UnappliedEntries, &candidate, &d.ProjectedPoints, &d.ExpectedPoints,
			&d.ProjectedVotes, &d.ExpectedVotes); err != nil {
			return report, err
		}
		if candidate != nil {
			d.CandidateID = *candidate
			report.Drifts = append(report.Drifts, d)
		}
	}
	return report, rows.Err()
}

// String implements fmt.Stringer for logs.
func (r ReconcileReport) String() string {
	return fmt.Sprintf("campaign=%s unapplied=%d drifts=%d", r.CampaignID, r.UnappliedEntries, len(r.Drifts))
}
