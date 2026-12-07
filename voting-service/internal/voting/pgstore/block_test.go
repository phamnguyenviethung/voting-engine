package pgstore_test

import (
	"context"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
)

func TestBlockedActorCannotVoteInThatCampaignOnly(t *testing.T) {
	ctx := context.Background()
	f, other := newFixture(t, nil), newFixture(t, nil)
	cheat, fan := "cheat-"+uuid.NewString(), "fan-"+uuid.NewString()
	before := f.cmd(cheat, "before", 0, 1)
	mustCast(t, f.votes, before)

	for range 2 { // repeating a decision is harmless
		if err := f.store.BlockActors(ctx, f.campaign.CampaignID, []string{cheat}, "integrity case"); err != nil {
			t.Fatal(err)
		}
	}
	if res := mustCast(t, f.votes, f.cmd(cheat, "after", 0, 1)); res.Rejection != voting.RejectActorBlocked {
		t.Fatalf("blocked actor: %+v", res)
	}
	if res := mustCast(t, f.votes, before); res.Outcome != voting.OutcomeAccepted || !res.Replayed {
		t.Fatalf("an earlier vote still replays: %+v", res)
	}
	if res := mustCast(t, f.votes, f.cmd(fan, "k", 0, 1)); res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("other actors: %+v", res)
	}
	if res := mustCast(t, other.votes, other.cmd(cheat, "k", 0, 1)); res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("other campaigns: %+v", res)
	}
	for actor, want := range map[string]bool{cheat: true, fan: false} {
		view, err := f.store.ActorQuota(ctx, f.campaign.CampaignID, actor)
		if err != nil || view.Blocked != want {
			t.Fatalf("quota view of %s: blocked=%v (%v)", actor, view.Blocked, err)
		}
	}
}

// A block waits for the actor's vote transaction in flight, so the review that lists the actor's votes next misses none.
func TestBlockWaitsForVoteInFlight(t *testing.T) {
	ctx := context.Background()
	f := newFixture(t, nil)
	actor := "cheat-" + uuid.NewString()
	done := make(chan error, 1)

	err := f.store.InTx(ctx, func(tx app.Tx) error {
		blocked, err := tx.ActorBlocked(ctx, f.campaign.CampaignID, actor)
		if err != nil || blocked {
			t.Fatalf("before the block: %v %v", blocked, err)
		}
		go func() { done <- f.store.BlockActors(ctx, f.campaign.CampaignID, []string{actor}, "integrity case") }()
		select {
		case err := <-done:
			t.Fatalf("the block must wait for the vote transaction (err=%v)", err)
		case <-time.After(500 * time.Millisecond):
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	if res := mustCast(t, f.votes, f.cmd(actor, "after", 0, 1)); res.Rejection != voting.RejectActorBlocked {
		t.Fatalf("after the block: %+v", res)
	}
}
