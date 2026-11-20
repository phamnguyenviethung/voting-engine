package ranking_test

import (
	"context"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/platform/testfixture"
	"github.com/votee/voting-service/internal/platform/testredis"
	"github.com/votee/voting-service/internal/ranking"
)

func TestCacheNeverMovesBackwards(t *testing.T) {
	rdb, prefix := testredis.Client(t)
	cache := ranking.NewRedisCache(rdb, prefix)
	ctx := context.Background()
	c, a, b := uuid.New(), uuid.New(), uuid.New()
	now := time.Now().UTC()

	put := func(cand uuid.UUID, points, entries int64) {
		t.Helper()
		if err := cache.Put(ctx, []ranking.Tally{{CampaignID: c, CandidateID: cand, Points: points, Votes: points, Entries: entries, UpdatedAt: now}}); err != nil {
			t.Fatal(err)
		}
	}
	put(a, 50, 5)
	put(a, 30, 3) // late, older write from another projector
	put(b, 50, 7)
	put(b, 40, 7) // same version (e.g. rebuild after a correction) is applied

	top, found, err := cache.Top(ctx, c, 10)
	if err != nil || !found || len(top) != 2 {
		t.Fatalf("top %+v found=%v err=%v", top, found, err)
	}
	if top[0].CandidateID != a || top[0].Points != 50 || top[0].Rank != 1 || top[1].Points != 40 || top[1].Rank != 2 {
		t.Fatalf("standings %+v", top)
	}
	if _, found, _ := cache.Top(ctx, uuid.New(), 10); found {
		t.Fatal("unknown campaign must be a cache miss")
	}
}

func TestReaderUsesCacheAndFallsBackToPostgres(t *testing.T) {
	rdb, prefix := testredis.Client(t)
	cache := ranking.NewRedisCache(rdb, prefix)
	p := ranking.NewProjector(testPool, ranking.WithCache(cache, nil))
	reader := ranking.NewReader(p, cache)
	ctx := context.Background()

	c := testfixture.NewCampaign(t, testPool, 3)
	c.CastMany(t, 30)
	if _, err := p.Apply(ctx, ledgerEntries(t, c.ID)); err != nil {
		t.Fatal(err)
	}
	fromPG, err := p.LiveRanking(ctx, c.ID, 10)
	if err != nil {
		t.Fatal(err)
	}

	view, err := reader.Live(ctx, c.ID, 10)
	if err != nil || view.Source != "redis" || !sameStandings(view.Standings, fromPG) {
		t.Fatalf("redis view %+v vs pg %+v (%v)", view, fromPG, err)
	}

	// Redis loses the data (flush, eviction, restart): served from PostgreSQL, then re-warmed.
	rdb.Del(ctx, prefix+"ranking:{"+c.ID.String()+"}:points", prefix+"ranking:{"+c.ID.String()+"}:meta")
	view, _ = reader.Live(ctx, c.ID, 10)
	if view.Source != "postgres" || !sameStandings(view.Standings, fromPG) {
		t.Fatalf("fallback view %+v", view)
	}
	if view, _ = reader.Live(ctx, c.ID, 10); view.Source != "redis" {
		t.Fatalf("cache not re-warmed: %+v", view)
	}

	// Redis unreachable: still correct.
	down := ranking.NewRedisCache(newDeadRedis(), prefix)
	if view, err := ranking.NewReader(p, down).Live(ctx, c.ID, 10); err != nil || view.Source != "postgres" {
		t.Fatalf("redis down: %+v %v", view, err)
	}
}

func TestInvalidationEntriesLowerTheTally(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 2)
	v := c.Cast(t, "inv", 0, 4)
	c.Cast(t, "inv2", 1, 1)
	p := ranking.NewProjector(testPool)
	ctx := context.Background()
	if _, err := p.Apply(ctx, ledgerEntries(t, c.ID)); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Store.InvalidateVote(ctx, v.VoteID, "test"); err != nil {
		t.Fatal(err)
	}
	if _, err := p.Apply(ctx, ledgerEntries(t, c.ID)); err != nil {
		t.Fatal(err)
	}
	standings, _ := p.LiveRanking(ctx, c.ID, 10)
	for _, s := range standings {
		if s.CandidateID == c.Candidates[0] && (s.Points != 0 || s.VoteCount != 0) {
			t.Fatalf("invalidated candidate still has %+v", s)
		}
	}
	assertConsistent(t, p, c.ID)
}
