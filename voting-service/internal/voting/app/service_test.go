package app_test

import (
	"context"
	"errors"
	"slices"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
)

var t0 = time.Date(2026, 12, 1, 12, 0, 0, 0, time.UTC)

func setup(t *testing.T, credit voting.CreditReserver) (*memStore, *app.Service, voting.CastVoteCommand) {
	t.Helper()
	campaign := voting.CampaignSnapshot{
		CampaignID: uuid.New(), Status: voting.CampaignActive, StartsAt: t0.Add(-time.Hour), EndsAt: t0.Add(time.Hour),
		Timezone: "UTC", SnapshotVersion: 3, RuleSetVersion: 1,
		Rules: voting.Rules{FreeVotesPerPeriod: 2, QuotaPeriod: voting.QuotaPeriodDay, MaxVotesPerRequest: 5,
			FreeVotePoints: 1, PaidVotePrice: 100, PaidVotePoints: 10},
	}
	candidate := voting.CandidateSnapshot{CandidateID: uuid.New(), Status: voting.CandidateActive}
	store := newMemStore(t0, campaign, candidate)
	var opts []app.Option
	if credit != nil {
		opts = append(opts, app.WithCredit(credit, time.Minute))
	}
	cmd := voting.CastVoteCommand{ActorID: "alice", Identity: voting.IdentityAccount, CampaignID: campaign.CampaignID, CandidateID: candidate.CandidateID,
		VoteType: voting.VoteFree, VoteCount: 1, IdempotencyKey: "k1"}
	return store, app.New(store, nil, opts...), cmd
}

func cast(t *testing.T, s *app.Service, cmd voting.CastVoteCommand) voting.CastResult {
	t.Helper()
	res, err := s.CastVote(context.Background(), cmd)
	if err != nil {
		t.Fatalf("cast: %v", err)
	}
	return res
}

func TestFreeVoteIsIdempotentAndQuotaRejectionIsFinal(t *testing.T) {
	store, svc, cmd := setup(t, nil)
	first := cast(t, svc, cmd)
	again := cast(t, svc, cmd)
	if first.Outcome != voting.OutcomeAccepted || !again.Replayed || again.Vote.VoteID != first.Vote.VoteID {
		t.Fatalf("first %+v again %+v", first, again)
	}
	cmd.IdempotencyKey, cmd.VoteCount = "k2", 2 // 1 + 2 > quota 2
	if res := cast(t, svc, cmd); res.Rejection != voting.RejectQuotaExceeded {
		t.Fatalf("got %+v", res)
	}
	if res := cast(t, svc, cmd); !res.Replayed || res.Rejection != voting.RejectQuotaExceeded {
		t.Fatalf("rejection must replay, got %+v", res)
	}
	cmd.VoteCount = 1
	if _, err := svc.CastVote(context.Background(), cmd); !errors.Is(err, voting.ErrIdempotencyKeyReused) {
		t.Fatalf("same key, different payload: %v", err)
	}
	if got := store.eventTypes(); !slices.Equal(got, []string{events.TypeVoteAccepted}) {
		t.Fatalf("outbox %v", got)
	}
}

func TestPaidVoteWithoutCreditServiceIsUnavailable(t *testing.T) {
	_, svc, cmd := setup(t, nil)
	cmd.VoteType = voting.VotePaid
	if _, err := svc.CastVote(context.Background(), cmd); !errors.Is(err, voting.ErrPaidVotingUnavailable) {
		t.Fatalf("got %v", err)
	}
}

func TestInsufficientCreditRejectsWithoutRelease(t *testing.T) {
	credit := &scriptedCredit{errs: []error{voting.ErrInsufficientCredit}}
	store, svc, cmd := setup(t, credit)
	cmd.VoteType = voting.VotePaid
	if res := cast(t, svc, cmd); res.Rejection != voting.RejectInsufficientCredit {
		t.Fatalf("got %+v", res)
	}
	if len(store.eventTypes()) != 0 {
		t.Fatalf("nothing was reserved, so nothing may be released: %v", store.eventTypes())
	}
	if res := cast(t, svc, cmd); !res.Replayed || res.Rejection != voting.RejectInsufficientCredit {
		t.Fatalf("got %+v", res)
	}
	if len(credit.keys) != 1 {
		t.Fatalf("a decided attempt must not reserve again, calls=%d", len(credit.keys))
	}
}

func TestUnknownReservationOutcomeKeepsAttemptPendingAndRetryResumesIt(t *testing.T) {
	credit := &scriptedCredit{errs: []error{errors.New("timeout")}}
	store, svc, cmd := setup(t, credit)
	cmd.VoteType, cmd.VoteCount = voting.VotePaid, 3
	if _, err := svc.CastVote(context.Background(), cmd); err == nil {
		t.Fatal("unknown outcome must surface as an error")
	}
	atts := store.attempts()
	if len(atts) != 1 || atts[0].State != voting.AttemptPendingReservation || atts[0].Amount != 300 {
		t.Fatalf("attempts %+v", atts)
	}

	res := cast(t, svc, cmd)
	if res.Outcome != voting.OutcomeAccepted || res.Vote.Points != 30 || *res.Vote.AttemptID != atts[0].ID {
		t.Fatalf("got %+v", res)
	}
	if len(credit.keys) != 2 || credit.keys[0] != credit.keys[1] || credit.keys[0] != atts[0].ID {
		t.Fatalf("retries must reuse the attempt id as reservation key: %v", credit.keys)
	}
	for _, c := range credit.campaigns {
		if c != cmd.CampaignID {
			t.Fatalf("credit must be reserved in the vote's campaign %s, got %v", cmd.CampaignID, credit.campaigns)
		}
	}
	if got := store.eventTypes(); !slices.Equal(got, []string{events.TypeVoteAccepted}) {
		t.Fatalf("outbox %v", got)
	}
}

func TestRejectionAfterReservationRequestsRelease(t *testing.T) {
	store, svc, cmd := setup(t, &scriptedCredit{})
	cmd.VoteType = voting.VotePaid
	limit := 0
	store.campaign.Rules.PaidVotesPerPeriod = &limit
	// Decide already rejects in Txn A (claim 1 > limit 0) without reserving.
	if res := cast(t, svc, cmd); res.Rejection != voting.RejectQuotaExceeded || len(store.eventTypes()) != 0 {
		t.Fatalf("got %+v events %v", res, store.eventTypes())
	}

	// A paid vote whose campaign closes between reservation and Txn B is rejected and released.
	store2, _, cmd2 := setup(t, nil)
	cmd2.VoteType = voting.VotePaid
	svc2 := app.New(store2, nil, app.WithCredit(&closingCredit{store: store2}, time.Minute))
	if res := cast(t, svc2, cmd2); res.Rejection != voting.RejectCampaignNotAccepting {
		t.Fatalf("got %+v", res)
	}
	if got := store2.eventTypes(); !slices.Equal(got, []string{events.TypeCreditReleaseRequested}) {
		t.Fatalf("outbox %v", got)
	}
}

// A paid vote whose access policy tightens between the reservation and Txn B is rejected for good and its credit is
// released at once, instead of staying pending until the sweeper runs.
func TestAccessPolicyChangeAfterReservationRejectsAndReleases(t *testing.T) {
	store, _, cmd := setup(t, nil)
	cmd.VoteType = voting.VotePaid
	svc := app.New(store, nil, app.WithCredit(&tighteningCredit{store: store}, time.Minute))

	res := cast(t, svc, cmd)
	if res.Outcome != voting.OutcomeRejected || res.Rejection != voting.RejectAccessDenied {
		t.Fatalf("got %+v", res)
	}
	if got := store.eventTypes(); !slices.Equal(got, []string{events.TypeCreditReleaseRequested}) {
		t.Fatalf("outbox %v", got)
	}
	if a := store.attempts()[0]; a.State != voting.AttemptRejected {
		t.Fatalf("attempt must be decided, not left pending: %+v", a)
	}
	if again := cast(t, svc, cmd); !again.Replayed || again.Rejection != voting.RejectAccessDenied {
		t.Fatalf("a retry replays the stored rejection: %+v", again)
	}

	// A paid vote whose campaign enables otp_max_age_seconds mid-reservation also rejects for good and releases credit.
	store2, _, cmd2 := setup(t, nil)
	cmd2.VoteType = voting.VotePaid
	svc2 := app.New(store2, nil, app.WithCredit(&stepUpTighteningCredit{store: store2}, time.Minute))
	res2 := cast(t, svc2, cmd2)
	if res2.Outcome != voting.OutcomeRejected || res2.Rejection != voting.RejectAccessDenied {
		t.Fatalf("step-up tightening got %+v", res2)
	}
	if got := store2.eventTypes(); !slices.Equal(got, []string{events.TypeCreditReleaseRequested}) {
		t.Fatalf("step-up outbox %v", got)
	}
}

type stepUpTighteningCredit struct{ store *memStore }

func (c *stepUpTighteningCredit) Reserve(context.Context, voting.ReservationRequest) (voting.Reservation, error) {
	c.store.mu.Lock()
	c.store.campaign.Rules.OtpMaxAgeSeconds = 300
	c.store.mu.Unlock()
	return voting.Reservation{ReservationID: uuid.New(), State: "RESERVED"}, nil
}

// tighteningCredit reserves successfully but first raises the campaign's minimum identity above the caller's.
type tighteningCredit struct{ store *memStore }

func (c *tighteningCredit) Reserve(context.Context, voting.ReservationRequest) (voting.Reservation, error) {
	c.store.mu.Lock()
	c.store.campaign.Rules.MinIdentity = voting.IdentityVerifiedAccount
	c.store.mu.Unlock()
	return voting.Reservation{ReservationID: uuid.New(), State: "RESERVED"}, nil
}

// closingCredit reserves successfully but pauses the campaign first, as if campaign-service
// changed it while the reservation was in flight.
type closingCredit struct{ store *memStore }

func (c *closingCredit) Reserve(context.Context, voting.ReservationRequest) (voting.Reservation, error) {
	c.store.mu.Lock()
	c.store.campaign.Status = voting.CampaignPaused
	c.store.mu.Unlock()
	return voting.Reservation{ReservationID: uuid.New(), State: "RESERVED"}, nil
}

func TestBlockedActorIsRejectedWithoutQuotaOrCredit(t *testing.T) {
	for _, voteType := range []voting.VoteType{voting.VoteFree, voting.VotePaid} {
		credit := &scriptedCredit{errs: []error{errors.New("credit must not be reserved")}}
		store, svc, cmd := setup(t, credit)
		cmd.VoteType = voteType
		store.blocked = map[string]bool{cmd.ActorID: true}

		res := cast(t, svc, cmd)
		if res.Outcome != voting.OutcomeRejected || res.Rejection != voting.RejectActorBlocked {
			t.Fatalf("%s: got %+v", voteType, res)
		}
		if len(store.eventTypes()) != 0 || len(store.attempts()) != 0 || len(store.state.quota) != 0 {
			t.Fatalf("%s: a blocked actor left traces: %v %v", voteType, store.eventTypes(), store.state.quota)
		}
		store.blocked = nil
		if again := cast(t, svc, cmd); !again.Replayed || again.Rejection != voting.RejectActorBlocked {
			t.Fatalf("%s: a retry replays the stored rejection: %+v", voteType, again)
		}
	}
}

// An actor blocked while the credit is being reserved is rejected in Txn B and the credit is released.
func TestActorBlockedAfterReservationRejectsAndReleases(t *testing.T) {
	store, _, cmd := setup(t, nil)
	cmd.VoteType = voting.VotePaid
	svc := app.New(store, nil, app.WithCredit(&blockingCredit{store: store, actor: cmd.ActorID}, time.Minute))

	if res := cast(t, svc, cmd); res.Rejection != voting.RejectActorBlocked {
		t.Fatalf("got %+v", res)
	}
	if got := store.eventTypes(); !slices.Equal(got, []string{events.TypeCreditReleaseRequested}) {
		t.Fatalf("outbox %v", got)
	}
	if a := store.attempts()[0]; a.State != voting.AttemptRejected {
		t.Fatalf("attempt must be decided: %+v", a)
	}
}

type blockingCredit struct {
	store *memStore
	actor string
}

func (c *blockingCredit) Reserve(context.Context, voting.ReservationRequest) (voting.Reservation, error) {
	c.store.mu.Lock()
	c.store.blocked = map[string]bool{c.actor: true}
	c.store.mu.Unlock()
	return voting.Reservation{ReservationID: uuid.New(), State: "RESERVED"}, nil
}

func TestResolveAttempt(t *testing.T) {
	store, svc, cmd := setup(t, &scriptedCredit{errs: []error{errors.New("down")}})
	cmd.VoteType = voting.VotePaid
	_, _ = svc.CastVote(context.Background(), cmd)
	id := store.attempts()[0].ID
	ctx := context.Background()

	if r, _ := svc.ResolveAttempt(ctx, id, time.Hour); r.Outcome != voting.ResolutionPending {
		t.Fatalf("young pending attempt: %+v", r)
	}
	store.now = t0.Add(2 * time.Hour)
	if r, _ := svc.ResolveAttempt(ctx, id, time.Hour); r.Outcome != voting.ResolutionRelease || r.Reason != string(voting.RejectAttemptAbandoned) {
		t.Fatalf("old pending attempt: %+v", r)
	}
	if a := store.attempts()[0]; a.State != voting.AttemptAbandoned {
		t.Fatalf("attempt must be abandoned before RELEASE is answered: %+v", a)
	}
	if res := cast(t, svc, cmd); !res.Replayed || res.Rejection != voting.RejectAttemptAbandoned {
		t.Fatalf("retry after abandonment: %+v", res)
	}
	if r, _ := svc.ResolveAttempt(ctx, uuid.New(), time.Hour); r.Reason != "UNKNOWN_ATTEMPT" {
		t.Fatalf("unknown attempt: %+v", r)
	}
}

func TestSweepAbandonsStaleAttemptsAndRequestsRelease(t *testing.T) {
	store, svc, cmd := setup(t, &scriptedCredit{errs: []error{errors.New("down"), errors.New("down")}})
	cmd.VoteType = voting.VotePaid
	_, _ = svc.CastVote(context.Background(), cmd)
	cmd.IdempotencyKey = "k2"
	_, _ = svc.CastVote(context.Background(), cmd)
	store.now = t0.Add(time.Hour)
	n, err := svc.SweepStaleAttempts(context.Background(), time.Minute, 1)
	if err != nil || n != 2 {
		t.Fatalf("swept %d, %v", n, err)
	}
	if got := store.eventTypes(); len(got) != 2 || got[0] != events.TypeCreditReleaseRequested {
		t.Fatalf("outbox %v", got)
	}
}
