package pgstore_test

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
)

// closeCampaign moves the fixture's snapshot to ENDED with ends_at in the past.
func closeCampaign(t *testing.T, f *fixture, endedAgo time.Duration) events.FinalizationRequestedV1 {
	t.Helper()
	closed := f.campaign
	closed.Status = voting.CampaignEnded
	closed.EndsAt = time.Now().UTC().Add(-endedAgo)
	closed.StartsAt = closed.EndsAt.Add(-2 * time.Hour)
	closed.SnapshotVersion = f.campaign.SnapshotVersion + 1
	f.apply(t, closed)
	f.campaign = closed
	return events.FinalizationRequestedV1{CampaignID: closed.CampaignID, EndsAt: closed.EndsAt, SnapshotVersion: closed.SnapshotVersion}
}

func TestFinalTallyFollowsTheLedgerAndIsIdempotent(t *testing.T) {
	ctx := context.Background()
	f := newFixture(t, nil)
	actor := "final-" + uuid.NewString()
	mustCast(t, f.votes, f.cmd(actor, "k1", 0, 3))
	mustCast(t, f.votes, f.cmd(actor, "k2", 1, 3))
	mustCast(t, f.votes, f.cmd(actor, "k3", 2, 1))

	req := closeCampaign(t, f, time.Minute)
	tally, created, err := f.store.ComputeFinalTally(ctx, req, 10*time.Second)
	if err != nil || !created {
		t.Fatalf("compute: created=%v err=%v", created, err)
	}
	if tally.TallyVersion != 1 || tally.EntryCount != 3 || len(tally.Standings) != 3 {
		t.Fatalf("tally %+v", tally)
	}
	if tally.Standings[0].Rank != 1 || tally.Standings[1].Rank != 1 || tally.Standings[2].Rank != 3 || tally.Standings[0].Points != 3 {
		t.Fatalf("standings %+v", tally.Standings)
	}

	again, created, err := f.store.ComputeFinalTally(ctx, req, 10*time.Second)
	if err != nil || created || again.TallyVersion != 1 || again.Checksum != tally.Checksum {
		t.Fatalf("recompute: %+v created=%v err=%v", again, created, err)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.outbox_event WHERE event_type = $1 AND aggregate_id = $2`,
		events.TypeFinalTallyComputed, f.campaign.CampaignID.String()); n != 1 {
		t.Fatalf("FinalTallyComputed events = %d, want 1", n)
	}
}

// A candidate who withdrew must not win: the others move up, and the votes stay in the ledger for audit.
func TestWithdrawnCandidatesAreNotRankedInTheFinalTally(t *testing.T) {
	ctx := context.Background()
	f := newFixture(t, nil)
	actor := "withdrawn-" + uuid.NewString()
	first := mustCast(t, f.votes, f.cmd(actor, "k1", 0, 5))
	mustCast(t, f.votes, f.cmd(actor, "k2", 1, 2))
	mustCast(t, f.votes, f.cmd(actor, "k3", 2, 1))
	f.campaign.Candidates[0].Status = voting.CandidateWithdrawn

	tally, created, err := f.store.ComputeFinalTally(ctx, closeCampaign(t, f, time.Minute), 10*time.Second)
	if err != nil || !created {
		t.Fatalf("compute: created=%v err=%v", created, err)
	}
	if tally.EntryCount != 3 || len(tally.Standings) != 2 || tally.Standings[0].CandidateID != f.candidates[1] || tally.Standings[0].Rank != 1 ||
		tally.Standings[1].CandidateID != f.candidates[2] || tally.Standings[1].Rank != 2 {
		t.Fatalf("tally %+v", tally)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.vote_ledger_entry WHERE campaign_id = $1 AND candidate_id = $2`,
		f.campaign.CampaignID, f.candidates[0]); n != 1 {
		t.Fatalf("ledger entries of the withdrawn candidate = %d, want 1", n)
	}
	// A later correction ranks by the same rule.
	inv, err := f.store.InvalidateVote(ctx, first.Vote.VoteID, "admin-1", "fraud")
	if err != nil || inv.NewTally == nil || len(inv.NewTally.Standings) != 2 {
		t.Fatalf("correction %+v (%v)", inv, err)
	}
}

func TestFinalizationWaitsForSnapshotAndBarrier(t *testing.T) {
	ctx := context.Background()
	f := newFixture(t, nil)
	mustCast(t, f.votes, f.cmd("x-"+uuid.NewString(), "k1", 0, 1))

	// The request is newer than the snapshot Voting Core has: it may still be accepting votes.
	ahead := events.FinalizationRequestedV1{CampaignID: f.campaign.CampaignID, SnapshotVersion: f.campaign.SnapshotVersion + 5}
	if _, _, err := f.store.ComputeFinalTally(ctx, ahead, 10*time.Second); !errors.Is(err, voting.ErrNotCaughtUp) {
		t.Fatalf("err = %v, want ErrNotCaughtUp", err)
	}

	req := closeCampaign(t, f, 2*time.Second) // ended 2 s ago, grace 10 s
	if _, _, err := f.store.ComputeFinalTally(ctx, req, 10*time.Second); !errors.Is(err, voting.ErrBarrierNotPassed) {
		t.Fatalf("err = %v, want ErrBarrierNotPassed", err)
	}
	if _, _, err := f.store.ComputeFinalTally(ctx, req, time.Second); err != nil {
		t.Fatalf("after the barrier: %v", err)
	}
}

func TestInvalidationIsIdempotentAndCorrectsFinalTally(t *testing.T) {
	ctx := context.Background()
	f := newFixture(t, nil)
	actor := "fraud-" + uuid.NewString()
	bad := mustCast(t, f.votes, f.cmd(actor, "k1", 0, 5)).Vote
	mustCast(t, f.votes, f.cmd(actor, "k2", 1, 2))

	req := closeCampaign(t, f, time.Minute)
	v1, _, err := f.store.ComputeFinalTally(ctx, req, time.Second)
	if err != nil {
		t.Fatal(err)
	}
	if v1.Standings[0].CandidateID != f.candidates[0] {
		t.Fatalf("v1 leader = %s", v1.Standings[0].CandidateID)
	}

	inv, err := f.store.InvalidateVote(ctx, bad.VoteID, "admin-1", "bot network")
	if err != nil || inv.AlreadyDone || inv.PointsDelta != -5 || inv.NewTally == nil || inv.NewTally.TallyVersion != 2 {
		t.Fatalf("invalidate: %+v %v", inv, err)
	}
	if inv.NewTally.Standings[0].CandidateID != f.candidates[1] {
		t.Fatalf("v2 leader = %+v", inv.NewTally.Standings)
	}

	again, err := f.store.InvalidateVote(ctx, bad.VoteID, "admin-1", "bot network")
	if err != nil || !again.AlreadyDone || again.NewTally != nil {
		t.Fatalf("second invalidation: %+v %v", again, err)
	}
	latest, err := f.store.FinalTally(ctx, f.campaign.CampaignID)
	if err != nil || latest.TallyVersion != 2 || latest.Reason == "finalization" {
		t.Fatalf("latest %+v %v", latest, err)
	}
	// The vote itself is untouched and v1 stays readable for audit.
	if n := countRows(t, `SELECT points FROM voting.vote WHERE vote_id = $1`, bad.VoteID); n != 5 {
		t.Fatalf("vote points = %d, want 5", n)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.final_tally WHERE campaign_id = $1 AND tally_version = 1`, f.campaign.CampaignID); n != 2 {
		t.Fatalf("v1 rows = %d", n)
	}
	if _, err := f.store.InvalidateVote(ctx, uuid.New(), "admin-1", "x"); !errors.Is(err, voting.ErrVoteNotFound) {
		t.Fatalf("unknown vote: %v", err)
	}
}
