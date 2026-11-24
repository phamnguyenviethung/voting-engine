// Package testfixture seeds campaigns and votes for integration tests of components that
// consume Voting Core data (projection, relay, end-to-end).
package testfixture

import (
	"context"
	"fmt"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

// Campaign is an open campaign with active candidates.
type Campaign struct {
	Store      *pgstore.Store
	Votes      *app.Service
	ID         uuid.UUID
	Candidates []uuid.UUID
}

// NewCampaign seeds an ACTIVE campaign (open for the next hour) with n candidates and a
// generous quota so tests are limited only by what they cast.
func NewCampaign(t testing.TB, pool *pgxpool.Pool, n int) *Campaign {
	t.Helper()
	now := time.Now().UTC()
	snap := voting.CampaignSnapshot{
		CampaignID: uuid.New(), Status: voting.CampaignActive,
		StartsAt: now.Add(-time.Hour), EndsAt: now.Add(time.Hour),
		Timezone: "UTC", SnapshotVersion: 1, RuleSetVersion: 1,
		Rules: voting.Rules{FreeVotesPerPeriod: 1000, QuotaPeriod: voting.QuotaPeriodDay,
			MaxVotesPerRequest: 10, FreeVotePoints: 1},
	}
	store := pgstore.New(pool)
	c := &Campaign{Store: store, Votes: app.New(store, store), ID: snap.CampaignID}
	for range n {
		id := uuid.New()
		c.Candidates = append(c.Candidates, id)
		snap.Candidates = append(snap.Candidates, voting.CandidateSnapshot{CandidateID: id, Status: voting.CandidateActive})
	}
	if _, err := c.Store.ApplyCampaignSnapshot(context.Background(), snap); err != nil {
		t.Fatalf("seed campaign: %v", err)
	}
	return c
}

// Cast casts count votes for candidate index i by actor and fails the test unless accepted.
func (c *Campaign) Cast(t testing.TB, actor string, i, count int) voting.Vote {
	t.Helper()
	res, err := c.Votes.CastVote(context.Background(), voting.CastVoteCommand{
		ActorID: actor, Identity: voting.IdentityAccount, CampaignID: c.ID, CandidateID: c.Candidates[i],
		VoteType: voting.VoteFree, VoteCount: count, IdempotencyKey: uuid.NewString(),
	})
	if err != nil || res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("cast vote: %+v %v", res, err)
	}
	return *res.Vote
}

// CastMany casts n single votes spread round-robin over candidates, from distinct actors.
func (c *Campaign) CastMany(t testing.TB, n int) {
	t.Helper()
	for i := range n {
		c.Cast(t, fmt.Sprintf("actor-%d-%s", i, c.ID), i%len(c.Candidates), 1+i%3)
	}
}
