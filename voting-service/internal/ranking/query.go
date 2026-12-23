package ranking

import (
	"context"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
)

// Standing is one candidate's position in the live ranking.
type Standing struct {
	Rank        int64     `json:"rank"`
	CandidateID uuid.UUID `json:"candidate_id"`
	Points      int64     `json:"points"`
	VoteCount   int64     `json:"vote_count"`
	UpdatedAt   time.Time `json:"updated_at"`
}

// LiveRanking returns the top candidates of a campaign. Ties share a rank ("1224" ranking).
// Candidates without accepted votes are absent, and so are the withdrawn ones the caller names. The result is
// eventually consistent.
func (p *Projector) LiveRanking(ctx context.Context, campaignID uuid.UUID, limit int, withdrawn ...uuid.UUID) ([]Standing, error) {
	if withdrawn == nil {
		withdrawn = []uuid.UUID{} // NULL would exclude every row
	}
	rows, err := p.pool.Query(ctx, `
		SELECT rank() OVER (ORDER BY points DESC), candidate_id, points, vote_count, updated_at
		  FROM ranking.candidate_tally
		 WHERE campaign_id = $1 AND candidate_id <> ALL($3)
		 ORDER BY points DESC, candidate_id
		 LIMIT $2`, campaignID, limit, withdrawn)
	if err != nil {
		return nil, fmt.Errorf("query live ranking: %w", err)
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (Standing, error) {
		var s Standing
		err := r.Scan(&s.Rank, &s.CandidateID, &s.Points, &s.VoteCount, &s.UpdatedAt)
		s.UpdatedAt = s.UpdatedAt.UTC()
		return s, err
	})
}
