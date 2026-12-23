package ranking_test

import (
	"context"
	"log/slog"
	"sync"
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

	top, found, err := cache.Top(ctx, c, 10, nil)
	if err != nil || !found || len(top) != 2 {
		t.Fatalf("top %+v found=%v err=%v", top, found, err)
	}
	if top[0].CandidateID != a || top[0].Points != 50 || top[0].Rank != 1 || top[1].Points != 40 || top[1].Rank != 2 {
		t.Fatalf("standings %+v", top)
	}
	if _, found, _ := cache.Top(ctx, uuid.New(), 10, nil); found {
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

	view, err := reader.Live(ctx, c.ID, 10, nil)
	if err != nil || view.Source != "redis" || !sameStandings(view.Standings, fromPG) {
		t.Fatalf("redis view %+v vs pg %+v (%v)", view, fromPG, err)
	}

	// Redis loses the data (flush, eviction, restart): served from PostgreSQL, then re-warmed.
	rdb.Del(ctx, prefix+"ranking:v2:{"+c.ID.String()+"}:points", prefix+"ranking:v2:{"+c.ID.String()+"}:meta")
	view, _ = reader.Live(ctx, c.ID, 10, nil)
	if view.Source != "postgres" || !sameStandings(view.Standings, fromPG) {
		t.Fatalf("fallback view %+v", view)
	}
	if view, _ = reader.Live(ctx, c.ID, 10, nil); view.Source != "redis" {
		t.Fatalf("cache not re-warmed: %+v", view)
	}

	// Redis unreachable: still correct.
	down := ranking.NewRedisCache(newDeadRedis(), prefix)
	if view, err := ranking.NewReader(p, down).Live(ctx, c.ID, 10, nil); err != nil || view.Source != "postgres" {
		t.Fatalf("redis down: %+v %v", view, err)
	}
}

// Redis loses the campaign while voting goes on: the next batch touches one candidate only, and the cache must not come
// back with just that one.
func TestAVoteAfterCacheLossKeepsEveryCandidateInTheLiveRanking(t *testing.T) {
	for _, lost := range [][]string{{":points", ":meta"}, {":points"}, {":meta"}} {
		rdb, prefix := testredis.Client(t)
		cache := ranking.NewRedisCache(rdb, prefix)
		p := ranking.NewProjector(testPool, ranking.WithCache(cache, slog.New(slog.DiscardHandler)))
		reader := ranking.NewReader(p, cache)
		ctx := context.Background()
		c := testfixture.NewCampaign(t, testPool, 3)
		for i := range 3 {
			c.Cast(t, "before-"+uuid.NewString(), i, i+1)
		}
		if _, err := p.Apply(ctx, ledgerEntries(t, c.ID)); err != nil {
			t.Fatal(err)
		}

		for _, key := range lost {
			rdb.Del(ctx, prefix+"ranking:v2:{"+c.ID.String()+"}"+key)
		}
		c.Cast(t, "after-"+uuid.NewString(), 0, 1)
		if _, err := p.Apply(ctx, ledgerEntries(t, c.ID)); err != nil {
			t.Fatal(err)
		}

		want, err := p.LiveRanking(ctx, c.ID, 10)
		if err != nil || len(want) != 3 {
			t.Fatalf("pg ranking %+v (%v)", want, err)
		}
		view, err := reader.Live(ctx, c.ID, 10, nil)
		if err != nil || view.Source != "redis" || !sameStandings(view.Standings, want) {
			t.Fatalf("lost %v: view %+v, want %+v (%v)", lost, view, want, err)
		}
	}
}

// Projectors racing to refill a lost cache while they apply votes must leave it equal to PostgreSQL.
func TestConcurrentProjectorsRefillALostCacheCompletely(t *testing.T) {
	rdb, prefix := testredis.Client(t)
	cache := ranking.NewRedisCache(rdb, prefix)
	p := ranking.NewProjector(testPool, ranking.WithCache(cache, slog.New(slog.DiscardHandler)))
	ctx := context.Background()
	c := testfixture.NewCampaign(t, testPool, 5)
	c.CastMany(t, 200)
	entries := ledgerEntries(t, c.ID)

	var wg sync.WaitGroup
	for w := range 8 {
		wg.Go(func() {
			for i := w; i < len(entries); i += 8 {
				if w == 0 && i%40 == 0 {
					rdb.Del(ctx, prefix+"ranking:v2:{"+c.ID.String()+"}:points", prefix+"ranking:v2:{"+c.ID.String()+"}:meta")
				}
				if _, err := p.Apply(ctx, entries[i:i+1]); err != nil {
					t.Error(err)
				}
			}
		})
	}
	wg.Wait()
	want, err := p.LiveRanking(ctx, c.ID, 10)
	if err != nil {
		t.Fatal(err)
	}
	got, found, err := cache.Top(ctx, c.ID, 10, nil)
	if err != nil || !found || !sameStandings(got, want) {
		t.Fatalf("cache %+v (found %v, %v), want %+v", got, found, err, want)
	}
}

func TestWithdrawnCandidatesAreNotInTheLiveRanking(t *testing.T) {
	rdb, prefix := testredis.Client(t)
	cache := ranking.NewRedisCache(rdb, prefix)
	p := ranking.NewProjector(testPool, ranking.WithCache(cache, slog.New(slog.DiscardHandler)))
	ctx := context.Background()
	c := testfixture.NewCampaign(t, testPool, 3)
	for i, votes := range []int{3, 2, 1} {
		c.Cast(t, "w-"+uuid.NewString(), i, votes)
	}
	if _, err := p.Apply(ctx, ledgerEntries(t, c.ID)); err != nil {
		t.Fatal(err)
	}
	withdrawn := []uuid.UUID{c.Candidates[0]}
	for source, reader := range map[string]*ranking.Reader{"redis": ranking.NewReader(p, cache), "postgres": ranking.NewReader(p, nil)} {
		view, err := reader.Live(ctx, c.ID, 2, withdrawn)
		if err != nil || view.Source != source || len(view.Standings) != 2 {
			t.Fatalf("%s: %+v (%v)", source, view, err)
		}
		if s := view.Standings; s[0].CandidateID != c.Candidates[1] || s[0].Rank != 1 || s[1].CandidateID != c.Candidates[2] || s[1].Rank != 2 {
			t.Fatalf("%s: standings %+v", source, s)
		}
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
	if _, err := c.Store.InvalidateVote(ctx, v.VoteID, "admin-1", "test"); err != nil {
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
