package pgstore

import (
	"context"
	"fmt"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
)

// ListActorVotes returns an actor's accepted votes, newest first, using keyset pagination.
func (s *Store) ListActorVotes(ctx context.Context, q voting.HistoryQuery) (voting.VotePage, error) {
	var afterAt *time.Time
	var afterID *uuid.UUID
	if q.After != nil {
		afterAt, afterID = &q.After.AcceptedAt, &q.After.VoteID
	}
	rows, err := s.pool.Query(ctx, `
		SELECT `+voteColumns+`
		  FROM voting.vote
		 WHERE actor_id = $1
		   AND ($2::uuid IS NULL OR campaign_id = $2)
		   AND ($3::timestamptz IS NULL OR (accepted_at, vote_id) < ($3, $4::uuid))
		 ORDER BY accepted_at DESC, vote_id DESC
		 LIMIT $5`,
		q.ActorID, q.CampaignID, afterAt, afterID, q.Limit+1)
	if err != nil {
		return voting.VotePage{}, fmt.Errorf("query vote history: %w", err)
	}
	defer rows.Close()

	page := voting.VotePage{Votes: make([]voting.Vote, 0, q.Limit)}
	for rows.Next() {
		v, err := scanVote(rows)
		if err != nil {
			return voting.VotePage{}, fmt.Errorf("scan vote: %w", err)
		}
		page.Votes = append(page.Votes, v)
	}
	if err := rows.Err(); err != nil {
		return voting.VotePage{}, fmt.Errorf("iterate vote history: %w", err)
	}
	if len(page.Votes) > q.Limit {
		page.Votes = page.Votes[:q.Limit]
		last := page.Votes[q.Limit-1]
		page.Next = &voting.HistoryCursor{AcceptedAt: last.AcceptedAt, VoteID: last.VoteID}
	}
	return page, nil
}
