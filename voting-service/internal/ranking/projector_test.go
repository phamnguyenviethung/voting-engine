package ranking_test

import (
	"context"
	"encoding/json"
	"errors"
	"math/rand/v2"
	"sync"
	"testing"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/platform/testfixture"
	"github.com/votee/voting-service/internal/ranking"
)

// ledgerEntries reads the campaign's ledger as the projection would receive it from events.
func ledgerEntries(t *testing.T, campaignID uuid.UUID) []ranking.Entry {
	t.Helper()
	rows, err := testPool.Query(context.Background(), `
		SELECT l.entry_id, l.campaign_id, l.candidate_id, l.points_delta,
		       CASE l.entry_type WHEN 'VOTE_ACCEPTED' THEN v.vote_count ELSE -v.vote_count END
		  FROM voting.vote_ledger_entry l JOIN voting.vote v USING (vote_id)
		 WHERE l.campaign_id = $1 ORDER BY l.entry_id`, campaignID)
	if err != nil {
		t.Fatal(err)
	}
	entries, err := pgx.CollectRows(rows, func(r pgx.CollectableRow) (ranking.Entry, error) {
		var e ranking.Entry
		return e, r.Scan(&e.LedgerEntryID, &e.CampaignID, &e.CandidateID, &e.Points, &e.Votes)
	})
	if err != nil {
		t.Fatal(err)
	}
	return entries
}

func assertConsistent(t *testing.T, p *ranking.Projector, campaignID uuid.UUID) {
	t.Helper()
	r, err := p.Reconcile(context.Background(), campaignID)
	if err != nil {
		t.Fatal(err)
	}
	if r.UnappliedEntries != 0 || len(r.Drifts) != 0 {
		t.Fatalf("projection inconsistent: unapplied=%d drifts=%+v", r.UnappliedEntries, r.Drifts)
	}
}

func TestApplyIsIdempotent(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 3)
	c.CastMany(t, 30)
	p := ranking.NewProjector(testPool)
	entries := ledgerEntries(t, c.ID)

	// Batch with in-batch duplicates.
	n, err := p.Apply(context.Background(), append(entries, entries[:5]...))
	if err != nil {
		t.Fatal(err)
	}
	if n != len(entries) {
		t.Fatalf("applied = %d, want %d", n, len(entries))
	}
	assertConsistent(t, p, c.ID)

	// Full redelivery.
	if n, err := p.Apply(context.Background(), entries); err != nil || n != 0 {
		t.Fatalf("redelivery applied %d (err %v), want 0", n, err)
	}
	assertConsistent(t, p, c.ID)
}

func TestConcurrentOverlappingApplies(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 4)
	c.CastMany(t, 200)
	p := ranking.NewProjector(testPool)
	entries := ledgerEntries(t, c.ID)

	// 8 workers each apply a random, overlapping half of the entries in small batches, as
	// after a consumer-group rebalance where two members process the same records.
	var wg sync.WaitGroup
	var mu sync.Mutex
	total := 0
	for w := range 8 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			rng := rand.New(rand.NewPCG(uint64(w), 42))
			shuffled := append([]ranking.Entry(nil), entries...)
			rng.Shuffle(len(shuffled), func(i, j int) { shuffled[i], shuffled[j] = shuffled[j], shuffled[i] })
			mine := shuffled[:len(shuffled)/2]
			for i := 0; i < len(mine); i += 17 {
				n, err := p.Apply(context.Background(), mine[i:min(i+17, len(mine))])
				if err != nil {
					t.Error(err)
					return
				}
				mu.Lock()
				total += n
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	// Whatever was not covered by the random halves.
	n, err := p.Apply(context.Background(), entries)
	if err != nil {
		t.Fatal(err)
	}
	if total+n != len(entries) {
		t.Fatalf("entries applied across workers = %d, want %d (each exactly once)", total+n, len(entries))
	}
	assertConsistent(t, p, c.ID)
}

func TestRebuildMatchesProjectionAndIgnoresLaterReplays(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 3)
	c.CastMany(t, 40)
	p := ranking.NewProjector(testPool)
	ctx := context.Background()
	entries := ledgerEntries(t, c.ID)

	if _, err := p.Apply(ctx, entries); err != nil {
		t.Fatal(err)
	}
	before, err := p.LiveRanking(ctx, c.ID, 10)
	if err != nil {
		t.Fatal(err)
	}

	res, err := p.RebuildCampaign(ctx, c.ID)
	if err != nil {
		t.Fatal(err)
	}
	if res.Entries != int64(len(entries)) || res.Candidates != 3 {
		t.Fatalf("rebuild result %+v", res)
	}
	after, _ := p.LiveRanking(ctx, c.ID, 10)
	if !sameStandings(before, after) {
		t.Fatalf("rebuild changed ranking:\n%+v\n%+v", before, after)
	}

	// Replaying the whole topic after a rebuild must not double count.
	if n, err := p.Apply(ctx, entries); err != nil || n != 0 {
		t.Fatalf("replay after rebuild applied %d (err %v), want 0", n, err)
	}
	assertConsistent(t, p, c.ID)
}

func TestRebuildConcurrentWithApplies(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 3)
	c.CastMany(t, 150)
	p := ranking.NewProjector(testPool)
	ctx := context.Background()
	entries := ledgerEntries(t, c.ID)

	var wg sync.WaitGroup
	for w := range 4 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := w * 10; i < len(entries); i += 40 {
				if _, err := p.Apply(ctx, entries[i:min(i+10, len(entries))]); err != nil {
					t.Error(err)
				}
			}
		}()
	}
	for range 5 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if _, err := p.RebuildCampaign(ctx, c.ID); err != nil {
				t.Error(err)
			}
		}()
	}
	wg.Wait()
	// Late redelivery of everything: entries already counted (by apply or rebuild) are ignored.
	if _, err := p.Apply(ctx, entries); err != nil {
		t.Fatal(err)
	}
	assertConsistent(t, p, c.ID)
}

func TestReconcileDetectsLagAndDrift(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 2)
	c.CastMany(t, 10)
	p := ranking.NewProjector(testPool)
	ctx := context.Background()
	entries := ledgerEntries(t, c.ID)

	if _, err := p.Apply(ctx, entries[:6]); err != nil {
		t.Fatal(err)
	}
	r, err := p.Reconcile(ctx, c.ID)
	if err != nil {
		t.Fatal(err)
	}
	if r.UnappliedEntries != 4 || len(r.Drifts) != 0 {
		t.Fatalf("lag report = %+v, want 4 unapplied and no drift", r)
	}

	// Tamper with the projection.
	if _, err := testPool.Exec(ctx, `UPDATE ranking.candidate_tally SET points = points + 100
		WHERE campaign_id = $1 AND candidate_id = $2`, c.ID, c.Candidates[0]); err != nil {
		t.Fatal(err)
	}
	r, _ = p.Reconcile(ctx, c.ID)
	if len(r.Drifts) != 1 || r.Drifts[0].CandidateID != c.Candidates[0] ||
		r.Drifts[0].ProjectedPoints-r.Drifts[0].ExpectedPoints != 100 {
		t.Fatalf("drift report = %+v", r)
	}

	if _, err := p.RebuildCampaign(ctx, c.ID); err != nil {
		t.Fatal(err)
	}
	assertConsistent(t, p, c.ID)
}

func TestLiveRankingSharesRankOnTies(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 3)
	c.Cast(t, "a", 0, 5)
	c.Cast(t, "b", 1, 5)
	c.Cast(t, "c", 2, 2)
	p := ranking.NewProjector(testPool)
	if _, err := p.RebuildCampaign(context.Background(), c.ID); err != nil {
		t.Fatal(err)
	}
	got, err := p.LiveRanking(context.Background(), c.ID, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 3 || got[0].Rank != 1 || got[1].Rank != 1 || got[2].Rank != 3 || got[2].Points != 2 {
		t.Fatalf("standings = %+v, want ranks 1,1,3", got)
	}
}

func TestDecode(t *testing.T) {
	payload, _ := json.Marshal(events.VoteAcceptedV1{
		VoteID: uuid.New(), CampaignID: uuid.New(), CandidateID: uuid.New(),
		VoteCount: 2, Points: 4, LedgerEntryID: 7,
	})
	envelope := func(eventType string, version int, p json.RawMessage) []byte {
		b, _ := json.Marshal(events.Envelope{EventID: uuid.New(), EventType: eventType, SchemaVersion: version, Payload: p})
		return b
	}

	e, ok, err := ranking.Decode(envelope(events.TypeVoteAccepted, 1, payload))
	if err != nil || !ok || e.LedgerEntryID != 7 || e.Points != 4 || e.Votes != 2 {
		t.Fatalf("valid event: %+v %v %v", e, ok, err)
	}
	if _, ok, err := ranking.Decode(envelope("voting.SomethingElse", 1, payload)); ok || err != nil {
		t.Fatalf("unrelated event: ok=%v err=%v, want ignored", ok, err)
	}
	poison := map[string][]byte{
		"not json":            []byte("{"),
		"unsupported version": envelope(events.TypeVoteAccepted, 2, payload),
		"bad payload":         envelope(events.TypeVoteAccepted, 1, json.RawMessage(`"x"`)),
		"missing ledger id":   envelope(events.TypeVoteAccepted, 1, json.RawMessage(`{"vote_count":1,"points":1}`)),
	}
	for name, v := range poison {
		if _, _, err := ranking.Decode(v); !errors.Is(err, ranking.ErrPoison) {
			t.Errorf("%s: err = %v, want ErrPoison", name, err)
		}
	}
}

func sameStandings(a, b []ranking.Standing) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i].CandidateID != b[i].CandidateID || a[i].Points != b[i].Points || a[i].VoteCount != b[i].VoteCount || a[i].Rank != b[i].Rank {
			return false
		}
	}
	return true
}
