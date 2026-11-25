package pgstore_test

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

// fixture wires the vote use cases (app) to the PostgreSQL adapter under test.
type fixture struct {
	store      *pgstore.Store
	votes      *app.Service
	campaign   voting.CampaignSnapshot
	candidates []uuid.UUID
}

// newFixture seeds a campaign that is open right now with three active candidates.
func newFixture(t *testing.T, mutate func(*voting.CampaignSnapshot)) *fixture {
	t.Helper()
	now := time.Now().UTC()
	c := voting.CampaignSnapshot{
		CampaignID:      uuid.New(),
		Status:          voting.CampaignActive,
		StartsAt:        now.Add(-time.Hour),
		EndsAt:          now.Add(time.Hour),
		Timezone:        "Asia/Ho_Chi_Minh",
		SnapshotVersion: 1,
		RuleSetVersion:  1,
		Rules: voting.Rules{
			FreeVotesPerPeriod: 10,
			QuotaPeriod:        voting.QuotaPeriodDay,
			MaxVotesPerRequest: 5,
			FreeVotePoints:     1,
		},
	}
	store := pgstore.New(testPool)
	f := &fixture{store: store, votes: app.New(store, store)}
	for range 3 {
		id := uuid.New()
		f.candidates = append(f.candidates, id)
		c.Candidates = append(c.Candidates, voting.CandidateSnapshot{CandidateID: id, Status: voting.CandidateActive})
	}
	if mutate != nil {
		mutate(&c)
	}
	f.campaign = c
	f.apply(t, c)
	return f
}

func (f *fixture) apply(t *testing.T, c voting.CampaignSnapshot) {
	t.Helper()
	applied, err := f.store.ApplyCampaignSnapshot(context.Background(), c)
	if err != nil {
		t.Fatalf("apply snapshot: %v", err)
	}
	if !applied {
		t.Fatal("snapshot unexpectedly not applied")
	}
}

func (f *fixture) cmd(actor, key string, candidate int, count int) voting.CastVoteCommand {
	return voting.CastVoteCommand{
		ActorID:        actor,
		Identity:       voting.IdentityAccount,
		CampaignID:     f.campaign.CampaignID,
		CandidateID:    f.candidates[candidate],
		VoteType:       voting.VoteFree,
		VoteCount:      count,
		IdempotencyKey: key,
	}
}

func mustCast(t *testing.T, s *app.Service, cmd voting.CastVoteCommand) voting.CastResult {
	t.Helper()
	res, err := s.CastVote(context.Background(), cmd)
	if err != nil {
		t.Fatalf("cast vote: %v", err)
	}
	return res
}

func countRows(t *testing.T, query string, args ...any) int {
	t.Helper()
	var n int
	if err := testPool.QueryRow(context.Background(), query, args...).Scan(&n); err != nil {
		t.Fatalf("count %q: %v", query, err)
	}
	return n
}

// assertInvariants checks cross-table invariants that must hold after any workload.
func assertInvariants(t *testing.T, campaignID uuid.UUID) {
	t.Helper()
	ctx := context.Background()

	var votes, votePoints, ledgerPoints, outbox, accepted int
	err := testPool.QueryRow(ctx, `
		SELECT
		  (SELECT count(*)                  FROM voting.vote WHERE campaign_id = $1),
		  (SELECT coalesce(sum(points), 0)  FROM voting.vote WHERE campaign_id = $1),
		  (SELECT coalesce(sum(points_delta), 0) FROM voting.vote_ledger_entry WHERE campaign_id = $1),
		  (SELECT count(*) FROM voting.outbox_event
		    WHERE event_type = 'voting.VoteAccepted' AND payload->>'campaign_id' = $1::text),
		  (SELECT count(*) FROM voting.idempotency_record WHERE campaign_id = $1 AND outcome = 'ACCEPTED')`,
		campaignID).Scan(&votes, &votePoints, &ledgerPoints, &outbox, &accepted)
	if err != nil {
		t.Fatal(err)
	}
	if votePoints != ledgerPoints {
		t.Errorf("Σ vote points (%d) != Σ ledger points (%d)", votePoints, ledgerPoints)
	}
	if outbox != votes {
		t.Errorf("VoteAccepted events (%d) != votes (%d)", outbox, votes)
	}
	if accepted != votes {
		t.Errorf("accepted idempotency records (%d) != votes (%d)", accepted, votes)
	}

	rows, err := testPool.Query(ctx, `
		SELECT v.actor_id, v.total, coalesce(q.used, 0)
		  FROM (SELECT actor_id, sum(vote_count) AS total FROM voting.vote
		         WHERE campaign_id = $1 AND vote_type = 'FREE' GROUP BY actor_id) v
		  LEFT JOIN (SELECT actor_id, sum(used) AS used FROM voting.vote_quota_usage
		              WHERE campaign_id = $1 AND scope_type = 'FREE_ACTOR_CAMPAIGN' GROUP BY actor_id) q
		    ON q.actor_id = v.actor_id`, campaignID)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	for rows.Next() {
		var actor string
		var total, used int
		if err := rows.Scan(&actor, &total, &used); err != nil {
			t.Fatal(err)
		}
		if total != used {
			t.Errorf("actor %s: Σ free vote_count (%d) != quota used (%d)", actor, total, used)
		}
	}
}

func TestAcceptedVoteWritesAllRecordsAtomically(t *testing.T) {
	f := newFixture(t, nil)
	res := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 3))

	if res.Outcome != voting.OutcomeAccepted || res.Replayed {
		t.Fatalf("unexpected result %+v", res)
	}
	v := res.Vote
	if v.Points != 3 || v.VoteCount != 3 || v.CampaignSnapshotVersion != 1 || v.RuleSetVersion != 1 {
		t.Fatalf("unexpected vote %+v", v)
	}
	if !v.AcceptedAt.After(f.campaign.StartsAt) || !v.AcceptedAt.Before(f.campaign.EndsAt) {
		t.Fatalf("accepted_at %s outside campaign window", v.AcceptedAt)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.outbox_event WHERE aggregate_id = $1 AND published_at IS NULL`, v.VoteID.String()); n != 1 {
		t.Fatalf("outbox events = %d, want 1", n)
	}
	assertInvariants(t, f.campaign.CampaignID)
}

func TestRetryWithSameKeyReplaysOriginalVote(t *testing.T) {
	f := newFixture(t, nil)
	first := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1))
	second := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1))

	if !second.Replayed || second.Outcome != voting.OutcomeAccepted {
		t.Fatalf("second call not replayed: %+v", second)
	}
	if *second.Vote != *first.Vote {
		t.Fatalf("replayed vote differs:\n first  %+v\n second %+v", first.Vote, second.Vote)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.vote WHERE campaign_id = $1`, f.campaign.CampaignID); n != 1 {
		t.Fatalf("votes = %d, want 1", n)
	}
	assertInvariants(t, f.campaign.CampaignID)
}

func TestSameKeyWithDifferentPayloadIsRejected(t *testing.T) {
	f := newFixture(t, nil)
	mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1))

	for name, cmd := range map[string]voting.CastVoteCommand{
		"other candidate": f.cmd("alice", "k1", 1, 1),
		"other count":     f.cmd("alice", "k1", 0, 2),
	} {
		if _, err := f.votes.CastVote(context.Background(), cmd); !errors.Is(err, voting.ErrIdempotencyKeyReused) {
			t.Errorf("%s: err = %v, want ErrIdempotencyKeyReused", name, err)
		}
	}
	// Keys are scoped per actor: another actor may use the same key.
	if res := mustCast(t, f.votes, f.cmd("bob", "k1", 1, 1)); res.Outcome != voting.OutcomeAccepted || res.Replayed {
		t.Fatalf("same key for another actor: %+v", res)
	}
}

func TestConcurrentRetriesWithSameKeyAcceptExactlyOnce(t *testing.T) {
	f := newFixture(t, nil)
	const n = 100

	var wg sync.WaitGroup
	start := make(chan struct{})
	results := make([]voting.CastResult, n)
	errs := make([]error, n)
	for i := range n {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-start
			results[i], errs[i] = f.votes.CastVote(context.Background(), f.cmd("alice", "same-key", 0, 1))
		}()
	}
	close(start)
	wg.Wait()

	var voteID uuid.UUID
	fresh := 0
	for i := range n {
		if errs[i] != nil {
			t.Fatalf("request %d: %v", i, errs[i])
		}
		if results[i].Outcome != voting.OutcomeAccepted {
			t.Fatalf("request %d: %+v", i, results[i])
		}
		if voteID == uuid.Nil {
			voteID = results[i].Vote.VoteID
		}
		if results[i].Vote.VoteID != voteID {
			t.Fatalf("request %d returned a different vote", i)
		}
		if !results[i].Replayed {
			fresh++
		}
	}
	if fresh != 1 {
		t.Fatalf("non-replayed responses = %d, want exactly 1", fresh)
	}
	if got := countRows(t, `SELECT count(*) FROM voting.vote WHERE campaign_id = $1`, f.campaign.CampaignID); got != 1 {
		t.Fatalf("votes = %d, want 1", got)
	}
	assertInvariants(t, f.campaign.CampaignID)
}

func TestConcurrentVotesNeverExceedQuota(t *testing.T) {
	f := newFixture(t, nil) // 10 free votes per actor per day
	const actors, perActor = 5, 40

	var wg sync.WaitGroup
	start := make(chan struct{})
	var mu sync.Mutex
	accepted := map[string]int{}
	rejected := 0
	for a := range actors {
		for i := range perActor {
			wg.Add(1)
			go func() {
				defer wg.Done()
				<-start
				actor := fmt.Sprintf("actor-%d", a)
				res, err := f.votes.CastVote(context.Background(), f.cmd(actor, fmt.Sprintf("k-%d", i), i%3, 1))
				mu.Lock()
				defer mu.Unlock()
				switch {
				case err != nil:
					t.Errorf("%s/%d: %v", actor, i, err)
				case res.Outcome == voting.OutcomeAccepted:
					accepted[actor]++
				case res.Rejection == voting.RejectQuotaExceeded:
					rejected++
				default:
					t.Errorf("%s/%d: unexpected %+v", actor, i, res)
				}
			}()
		}
	}
	close(start)
	wg.Wait()

	for a := range actors {
		if got := accepted[fmt.Sprintf("actor-%d", a)]; got != 10 {
			t.Errorf("actor-%d accepted = %d, want 10", a, got)
		}
	}
	if rejected != actors*(perActor-10) {
		t.Errorf("rejected = %d, want %d", rejected, actors*(perActor-10))
	}
	assertInvariants(t, f.campaign.CampaignID)
}

func TestFailedCandidateClaimRollsBackCampaignClaim(t *testing.T) {
	limit := 2
	f := newFixture(t, func(c *voting.CampaignSnapshot) { c.Rules.FreeVotesPerCandidatePerPeriod = &limit })

	if res := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 2)); res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("first vote: %+v", res)
	}
	// Campaign scope (2+1 <= 10) succeeds first, then candidate scope (2+1 > 2) fails.
	res := mustCast(t, f.votes, f.cmd("alice", "k2", 0, 1))
	if res.Rejection != voting.RejectQuotaExceeded {
		t.Fatalf("second vote: %+v, want QUOTA_EXCEEDED", res)
	}
	used := countRows(t, `SELECT used FROM voting.vote_quota_usage
		WHERE campaign_id = $1 AND actor_id = 'alice' AND scope_type = 'FREE_ACTOR_CAMPAIGN'`, f.campaign.CampaignID)
	if used != 2 {
		t.Fatalf("campaign quota used = %d, want 2 (savepoint must undo the partial claim)", used)
	}
	// Another candidate still has room.
	if res := mustCast(t, f.votes, f.cmd("alice", "k3", 1, 2)); res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("vote for another candidate: %+v", res)
	}
	assertInvariants(t, f.campaign.CampaignID)
}

func TestZeroQuotaNeverCreatesCounterRow(t *testing.T) {
	f := newFixture(t, func(c *voting.CampaignSnapshot) { c.Rules.FreeVotesPerPeriod = 0 })
	if res := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1)); res.Rejection != voting.RejectQuotaExceeded {
		t.Fatalf("result %+v, want QUOTA_EXCEEDED", res)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.vote_quota_usage WHERE campaign_id = $1`, f.campaign.CampaignID); n != 0 {
		t.Fatalf("quota rows = %d, want 0", n)
	}
}

func TestRejectionIsFinalForItsKey(t *testing.T) {
	f := newFixture(t, func(c *voting.CampaignSnapshot) { c.Status = voting.CampaignPaused })
	if res := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1)); res.Rejection != voting.RejectCampaignNotAccepting {
		t.Fatalf("result %+v, want CAMPAIGN_NOT_ACCEPTING_VOTES", res)
	}

	resumed := f.campaign
	resumed.Status = voting.CampaignActive
	resumed.SnapshotVersion = 2
	f.apply(t, resumed)

	again := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1))
	if !again.Replayed || again.Rejection != voting.RejectCampaignNotAccepting {
		t.Fatalf("retry with same key: %+v, want replayed rejection", again)
	}
	if res := mustCast(t, f.votes, f.cmd("alice", "k2", 0, 1)); res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("new key after resume: %+v", res)
	}
}

func TestVotesOutsideWindowAreRejected(t *testing.T) {
	now := time.Now().UTC()
	tests := map[string]func(*voting.CampaignSnapshot){
		"ended":       func(c *voting.CampaignSnapshot) { c.StartsAt, c.EndsAt = now.Add(-2*time.Hour), now.Add(-time.Second) },
		"not started": func(c *voting.CampaignSnapshot) { c.StartsAt, c.EndsAt = now.Add(time.Hour), now.Add(2*time.Hour) },
	}
	for name, mutate := range tests {
		t.Run(name, func(t *testing.T) {
			f := newFixture(t, mutate)
			if res := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1)); res.Rejection != voting.RejectCampaignNotAccepting {
				t.Fatalf("result %+v, want CAMPAIGN_NOT_ACCEPTING_VOTES", res)
			}
		})
	}
}

func TestUnknownCampaignIsNotRecorded(t *testing.T) {
	f := newFixture(t, nil)
	pending := f.campaign
	pending.CampaignID = uuid.New()

	cmd := f.cmd("alice", "k1", 0, 1)
	cmd.CampaignID = pending.CampaignID
	if _, err := f.votes.CastVote(context.Background(), cmd); !errors.Is(err, voting.ErrCampaignNotFound) {
		t.Fatalf("err = %v, want ErrCampaignNotFound", err)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.idempotency_record WHERE campaign_id = $1`, pending.CampaignID); n != 0 {
		t.Fatalf("idempotency rows = %d, want 0", n)
	}

	// Once the snapshot arrives, the same key succeeds.
	f.apply(t, pending)
	if res := mustCast(t, f.votes, cmd); res.Outcome != voting.OutcomeAccepted || res.Replayed {
		t.Fatalf("after snapshot: %+v", res)
	}
}

func TestUnknownAndWithdrawnCandidates(t *testing.T) {
	f := newFixture(t, func(c *voting.CampaignSnapshot) { c.Candidates[1].Status = voting.CandidateWithdrawn })

	cmd := f.cmd("alice", "k1", 0, 1)
	cmd.CandidateID = uuid.New()
	if _, err := f.votes.CastVote(context.Background(), cmd); !errors.Is(err, voting.ErrCandidateNotFound) {
		t.Fatalf("err = %v, want ErrCandidateNotFound", err)
	}
	if res := mustCast(t, f.votes, f.cmd("alice", "k2", 1, 1)); res.Rejection != voting.RejectCandidateNotEligible {
		t.Fatalf("withdrawn candidate: %+v", res)
	}
}

func TestStaleSnapshotIsIgnored(t *testing.T) {
	f := newFixture(t, nil)
	v3 := f.campaign
	v3.SnapshotVersion = 3
	v3.Status = voting.CampaignPaused
	f.apply(t, v3)

	stale := f.campaign
	stale.SnapshotVersion = 2
	for _, s := range []voting.CampaignSnapshot{stale, v3} { // older and duplicate versions
		applied, err := f.store.ApplyCampaignSnapshot(context.Background(), s)
		if err != nil || applied {
			t.Fatalf("version %d: applied=%v err=%v, want ignored", s.SnapshotVersion, applied, err)
		}
	}
	if res := mustCast(t, f.votes, f.cmd("alice", "k1", 0, 1)); res.Rejection != voting.RejectCampaignNotAccepting {
		t.Fatalf("stale snapshot overwrote newer state: %+v", res)
	}
}

func TestActorHistoryPagination(t *testing.T) {
	f := newFixture(t, nil)
	other := newFixture(t, nil)
	alice := "alice-" + uuid.NewString() // actors are shared across tests in this database
	var want []uuid.UUID
	for i := range 5 {
		res := mustCast(t, f.votes, f.cmd(alice, fmt.Sprintf("k%d", i), i%3, 1))
		want = append([]uuid.UUID{res.Vote.VoteID}, want...) // newest first
	}
	mustCast(t, other.votes, other.cmd(alice, "k-other", 0, 1))
	mustCast(t, f.votes, f.cmd("bob", "k-bob", 0, 1))

	q := voting.HistoryQuery{ActorID: alice, CampaignID: &f.campaign.CampaignID, Limit: 2}
	var got []uuid.UUID
	pages := 0
	for {
		page, err := f.store.ListActorVotes(context.Background(), q)
		if err != nil {
			t.Fatal(err)
		}
		pages++
		for _, v := range page.Votes {
			got = append(got, v.VoteID)
		}
		if page.Next == nil {
			break
		}
		q.After = page.Next
	}
	if pages != 3 || fmt.Sprint(got) != fmt.Sprint(want) {
		t.Fatalf("pages=%d got=%v want=%v", pages, got, want)
	}

	all, err := f.store.ListActorVotes(context.Background(), voting.HistoryQuery{ActorID: alice, Limit: 50})
	if err != nil {
		t.Fatal(err)
	}
	if len(all.Votes) != 6 {
		t.Fatalf("unfiltered history = %d votes, want 6", len(all.Votes))
	}
}

func TestPoolEnforcesTransactionTimeout(t *testing.T) {
	var v string
	if err := testPool.QueryRow(context.Background(), `SELECT current_setting('transaction_timeout')`).Scan(&v); err != nil {
		t.Fatal(err)
	}
	if v != "5s" {
		t.Fatalf("transaction_timeout = %q, want 5s (closing barrier, ADR-0005)", v)
	}
}

func TestAcceptedAtIsUTC(t *testing.T) {
	f := newFixture(t, nil)
	res := mustCast(t, f.votes, f.cmd("utc-"+uuid.NewString(), "k1", 0, 1))
	if res.Vote.AcceptedAt.Location() != time.UTC {
		t.Fatalf("accepted_at location = %s, want UTC", res.Vote.AcceptedAt.Location())
	}
}

func TestCampaignNamesComeFromTheSnapshot(t *testing.T) {
	f := newFixture(t, func(c *voting.CampaignSnapshot) {
		c.Name = "Song of the year"
		c.Candidates[0].Name = "Alpha"
		c.Candidates[1].Name = "Beta" // the third candidate has no name
	})
	got, err := f.store.CampaignNames(context.Background(), f.campaign.CampaignID)
	if err != nil {
		t.Fatal(err)
	}
	if got.Name != "Song of the year" || got.Candidates[f.candidates[0]] != "Alpha" || got.Candidates[f.candidates[1]] != "Beta" {
		t.Fatalf("names = %+v", got)
	}
	if _, ok := got.Candidates[f.candidates[2]]; ok {
		t.Fatalf("an unnamed candidate must have no entry: %+v", got)
	}
	// a newer snapshot replaces the names; a stale one does not
	newer := f.campaign
	newer.SnapshotVersion, newer.Name = 2, "Song of the decade"
	newer.Candidates = append([]voting.CandidateSnapshot(nil), f.campaign.Candidates...)
	newer.Candidates[0].Name = "Alpha 2"
	f.apply(t, newer)
	got, _ = f.store.CampaignNames(context.Background(), f.campaign.CampaignID)
	if got.Name != "Song of the decade" || got.Candidates[f.candidates[0]] != "Alpha 2" {
		t.Fatalf("after a newer snapshot: %+v", got)
	}
	if _, err := f.store.CampaignNames(context.Background(), uuid.New()); !errors.Is(err, voting.ErrCampaignNotFound) {
		t.Fatalf("unknown campaign: %v", err)
	}
}

func TestActorQuotaFollowsTheVotesTheActorCast(t *testing.T) {
	f := newFixture(t, func(c *voting.CampaignSnapshot) {
		c.Rules.FreeVotesPerPeriod = 6
		c.Rules.FreeVotesPerCandidatePerPeriod = func() *int { n := 2; return &n }()
	})
	ctx := context.Background()

	fresh, err := f.store.ActorQuota(ctx, f.campaign.CampaignID, "u1")
	if err != nil {
		t.Fatal(err)
	}
	if fresh.Free.Used != 0 || fresh.Free.Remaining != 6 || len(fresh.Free.Candidates) != 3 || !fresh.AcceptingVotes {
		t.Fatalf("before any vote: %+v", fresh)
	}

	mustCast(t, f.votes, f.cmd("u1", "k1", 0, 2))
	mustCast(t, f.votes, f.cmd("u1", "k2", 1, 1))
	mustCast(t, f.votes, f.cmd("u2", "k3", 0, 1)) // another actor

	got, err := f.store.ActorQuota(ctx, f.campaign.CampaignID, "u1")
	if err != nil {
		t.Fatal(err)
	}
	if got.Free.Used != 3 || got.Free.Remaining != 3 {
		t.Fatalf("free = %+v", got.Free.QuotaBudget)
	}
	byCandidate := map[uuid.UUID]voting.CandidateQuota{}
	for _, c := range got.Free.Candidates {
		byCandidate[c.CandidateID] = c
	}
	if byCandidate[f.candidates[0]].Remaining != 0 || byCandidate[f.candidates[1]].Remaining != 1 || byCandidate[f.candidates[2]].Remaining != 2 {
		t.Fatalf("per candidate = %+v", got.Free.Candidates)
	}
	// the view agrees with what a vote does: the exhausted candidate is refused, another one is not
	if res := mustCast(t, f.votes, f.cmd("u1", "k4", 0, 1)); res.Outcome != voting.OutcomeRejected || res.Rejection != voting.RejectQuotaExceeded {
		t.Fatalf("a vote for the exhausted candidate: %+v", res)
	}
	if res := mustCast(t, f.votes, f.cmd("u1", "k5", 2, 1)); res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("a vote for a candidate with quota left: %+v", res)
	}
	if _, err := f.store.ActorQuota(ctx, uuid.New(), "u1"); !errors.Is(err, voting.ErrCampaignNotFound) {
		t.Fatalf("unknown campaign: %v", err)
	}
}
