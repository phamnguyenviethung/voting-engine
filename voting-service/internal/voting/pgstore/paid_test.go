package pgstore_test

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

// fakeCredit simulates credit-service: idempotent reservations by key and a balance per
// account. hook runs before answering, to inject failures or concurrent changes.
type fakeCredit struct {
	mu           sync.Mutex
	balance      map[string]int64
	reservations map[uuid.UUID]voting.Reservation
	calls        int
	hook         func(req voting.ReservationRequest) error
}

func newFakeCredit(balances map[string]int64) *fakeCredit {
	return &fakeCredit{balance: balances, reservations: map[uuid.UUID]voting.Reservation{}}
}

func (f *fakeCredit) Reserve(_ context.Context, req voting.ReservationRequest) (voting.Reservation, error) {
	f.mu.Lock()
	f.calls++
	hook := f.hook
	f.mu.Unlock()
	if hook != nil {
		if err := hook(req); err != nil {
			return voting.Reservation{}, err
		}
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if r, ok := f.reservations[req.ReservationKey]; ok {
		return r, nil
	}
	if f.balance[req.AccountID] < req.Amount {
		return voting.Reservation{}, voting.ErrInsufficientCredit
	}
	f.balance[req.AccountID] -= req.Amount
	r := voting.Reservation{ReservationID: uuid.New(), State: "RESERVED"}
	f.reservations[req.ReservationKey] = r
	return r, nil
}

func (f *fakeCredit) count() (calls, reservations int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.calls, len(f.reservations)
}

func paidRules(c *voting.CampaignSnapshot) {
	c.Rules.PaidVotePrice = 100
	c.Rules.PaidVotePoints = 10
}

type paidFixture struct {
	*fixture
	credit *fakeCredit
	actor  string
}

func newPaidFixture(t *testing.T, balance int64, mutate func(*voting.CampaignSnapshot)) *paidFixture {
	t.Helper()
	f := newFixture(t, func(c *voting.CampaignSnapshot) {
		paidRules(c)
		if mutate != nil {
			mutate(c)
		}
	})
	actor := "payer-" + uuid.NewString()
	credit := newFakeCredit(map[string]int64{actor: balance})
	f.store = pgstore.New(testPool, pgstore.WithCredit(credit, time.Minute))
	return &paidFixture{fixture: f, credit: credit, actor: actor}
}

func (f *paidFixture) paid(key string, count int) voting.CastVoteCommand {
	cmd := f.cmd(f.actor, key, 0, count)
	cmd.VoteType = voting.VotePaid
	return cmd
}

func outboxPayloads(t *testing.T, eventType, field, value string) []map[string]any {
	t.Helper()
	rows, err := testPool.Query(context.Background(),
		`SELECT payload FROM voting.outbox_event WHERE event_type = $1 AND payload->>$2 = $3`, eventType, field, value)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	var out []map[string]any
	for rows.Next() {
		var raw []byte
		if err := rows.Scan(&raw); err != nil {
			t.Fatal(err)
		}
		var m map[string]any
		_ = json.Unmarshal(raw, &m)
		out = append(out, m)
	}
	return out
}

func attemptState(t *testing.T, id uuid.UUID) string {
	t.Helper()
	var s string
	if err := testPool.QueryRow(context.Background(), `SELECT state FROM voting.vote_attempt WHERE attempt_id = $1`, id).Scan(&s); err != nil {
		t.Fatal(err)
	}
	return s
}

func pendingAttempt(t *testing.T, actor string) uuid.UUID {
	t.Helper()
	var id uuid.UUID
	if err := testPool.QueryRow(context.Background(),
		`SELECT attempt_id FROM voting.vote_attempt WHERE actor_id = $1 ORDER BY created_at DESC LIMIT 1`, actor).Scan(&id); err != nil {
		t.Fatal(err)
	}
	return id
}

func TestPaidVoteAcceptedAndCaptureEventEmitted(t *testing.T) {
	f := newPaidFixture(t, 1000, func(c *voting.CampaignSnapshot) { c.Rules.FreeVotesPerPeriod = 0 })
	res := mustCast(t, f.store, f.paid("p1", 3))
	if res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("result %+v", res)
	}
	v := res.Vote
	if v.VoteType != voting.VotePaid || v.Points != 30 || v.AttemptID == nil || v.CreditReservationID == nil {
		t.Fatalf("vote %+v", v)
	}
	if got := attemptState(t, *v.AttemptID); got != "ACCEPTED" {
		t.Fatalf("attempt state %s", got)
	}
	ev := outboxPayloads(t, events.TypeVoteAccepted, "vote_id", v.VoteID.String())
	if len(ev) != 1 || ev[0]["reservation_id"] != v.CreditReservationID.String() || ev[0]["credit_amount"] != float64(300) {
		t.Fatalf("VoteAccepted payload %+v", ev)
	}

	again := mustCast(t, f.store, f.paid("p1", 3))
	if !again.Replayed || again.Vote.VoteID != v.VoteID {
		t.Fatalf("replay %+v", again)
	}
	if calls, n := f.credit.count(); calls != 1 || n != 1 {
		t.Fatalf("credit calls=%d reservations=%d, want 1/1", calls, n)
	}
	assertInvariants(t, f.campaign.CampaignID)
}

func TestInsufficientCreditIsFinal(t *testing.T) {
	f := newPaidFixture(t, 50, nil)
	res := mustCast(t, f.store, f.paid("p1", 1))
	if res.Rejection != voting.RejectInsufficientCredit {
		t.Fatalf("result %+v", res)
	}
	if got := attemptState(t, pendingAttempt(t, f.actor)); got != "REJECTED" {
		t.Fatalf("attempt state %s", got)
	}
	if ev := outboxPayloads(t, events.TypeCreditReleaseRequested, "account_id", f.actor); len(ev) != 0 {
		t.Fatalf("nothing was reserved, but release requested: %+v", ev)
	}
	if again := mustCast(t, f.store, f.paid("p1", 1)); !again.Replayed || again.Rejection != voting.RejectInsufficientCredit {
		t.Fatalf("replay %+v", again)
	}
}

func TestUnknownReservationOutcomeIsResumedWithSameKey(t *testing.T) {
	f := newPaidFixture(t, 1000, nil)
	f.credit.hook = func(voting.ReservationRequest) error { return errors.New("timeout") }

	if _, err := f.store.CastVote(context.Background(), f.paid("p1", 1)); err == nil {
		t.Fatal("want error while credit-service times out")
	}
	id := pendingAttempt(t, f.actor)
	if got := attemptState(t, id); got != "PENDING_RESERVATION" {
		t.Fatalf("attempt state %s", got)
	}

	f.credit.hook = nil
	res := mustCast(t, f.store, f.paid("p1", 1))
	if res.Outcome != voting.OutcomeAccepted || *res.Vote.AttemptID != id {
		t.Fatalf("resumed result %+v, want acceptance of attempt %s", res, id)
	}
	if _, n := f.credit.count(); n != 1 {
		t.Fatalf("reservations = %d, want 1", n)
	}
}

func TestRejectionAfterReservationRequestsRelease(t *testing.T) {
	f := newPaidFixture(t, 1000, nil)
	// The campaign is paused while the reservation is in flight.
	f.credit.hook = func(voting.ReservationRequest) error {
		paused := f.campaign
		paused.Status = voting.CampaignPaused
		paused.SnapshotVersion = 2
		_, err := f.store.ApplyCampaignSnapshot(context.Background(), paused)
		return err
	}
	res := mustCast(t, f.store, f.paid("p1", 2))
	if res.Rejection != voting.RejectCampaignNotAccepting {
		t.Fatalf("result %+v", res)
	}
	ev := outboxPayloads(t, events.TypeCreditReleaseRequested, "account_id", f.actor)
	if len(ev) != 1 || ev[0]["reservation_id"] == nil || ev[0]["reason"] != string(voting.RejectCampaignNotAccepting) {
		t.Fatalf("release events %+v", ev)
	}
}

func TestConcurrentPaidRetriesProduceOneVoteAndOneReservation(t *testing.T) {
	f := newPaidFixture(t, 1000, nil)
	var wg sync.WaitGroup
	results := make([]voting.CastResult, 20)
	errs := make([]error, 20)
	for i := range 20 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			results[i], errs[i] = f.store.CastVote(context.Background(), f.paid("same", 1))
		}()
	}
	wg.Wait()
	var voteID uuid.UUID
	for i := range 20 {
		if errs[i] != nil || results[i].Outcome != voting.OutcomeAccepted {
			t.Fatalf("request %d: %+v %v", i, results[i], errs[i])
		}
		if voteID == uuid.Nil {
			voteID = results[i].Vote.VoteID
		}
		if results[i].Vote.VoteID != voteID {
			t.Fatal("different votes for the same key")
		}
	}
	if _, n := f.credit.count(); n != 1 {
		t.Fatalf("reservations = %d, want 1", n)
	}
	assertInvariants(t, f.campaign.CampaignID)
}

func TestSweeperAbandonsStuckAttemptsForever(t *testing.T) {
	f := newPaidFixture(t, 1000, nil)
	f.credit.hook = func(voting.ReservationRequest) error { return errors.New("timeout") }
	if _, err := f.store.CastVote(context.Background(), f.paid("p1", 1)); err == nil {
		t.Fatal("want error")
	}
	id := pendingAttempt(t, f.actor)

	if n, err := f.store.SweepStaleAttempts(context.Background(), 0, 10); err != nil || n < 1 {
		t.Fatalf("sweep n=%d err=%v", n, err)
	}
	if got := attemptState(t, id); got != "ABANDONED" {
		t.Fatalf("attempt state %s", got)
	}
	if ev := outboxPayloads(t, events.TypeCreditReleaseRequested, "reservation_key", id.String()); len(ev) != 1 {
		t.Fatalf("release events %+v", ev)
	}

	// Credit recovers, the client retries the same key: the abandoned attempt is never revived.
	f.credit.hook = nil
	res := mustCast(t, f.store, f.paid("p1", 1))
	if res.Rejection != voting.RejectAttemptAbandoned || !res.Replayed {
		t.Fatalf("retry after abandon: %+v", res)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.vote WHERE actor_id = $1`, f.actor); n != 0 {
		t.Fatalf("votes = %d, want 0", n)
	}
}

func TestResolveAttempt(t *testing.T) {
	ctx := context.Background()
	f := newPaidFixture(t, 1000, nil)

	accepted := mustCast(t, f.store, f.paid("ok", 1))
	if r, _ := f.store.ResolveAttempt(ctx, *accepted.Vote.AttemptID, time.Minute); r.Outcome != voting.ResolutionCapture {
		t.Fatalf("accepted: %+v", r)
	}
	if r, _ := f.store.ResolveAttempt(ctx, uuid.New(), time.Minute); r.Outcome != voting.ResolutionRelease {
		t.Fatalf("unknown: %+v", r)
	}

	f.credit.hook = func(voting.ReservationRequest) error { return errors.New("timeout") }
	if _, err := f.store.CastVote(ctx, f.paid("stuck", 1)); err == nil {
		t.Fatal("want error")
	}
	id := pendingAttempt(t, f.actor)
	if r, _ := f.store.ResolveAttempt(ctx, id, time.Hour); r.Outcome != voting.ResolutionPending {
		t.Fatalf("young pending attempt must not be released: %+v", r)
	}
	r, err := f.store.ResolveAttempt(ctx, id, 0)
	if err != nil || r.Outcome != voting.ResolutionRelease || attemptState(t, id) != "ABANDONED" {
		t.Fatalf("old pending: %+v %v state=%s", r, err, attemptState(t, id))
	}
	// Asking again is stable.
	if r, _ := f.store.ResolveAttempt(ctx, id, 0); r.Outcome != voting.ResolutionRelease {
		t.Fatalf("second resolution: %+v", r)
	}
}

func TestPaidAntiWhaleCap(t *testing.T) {
	cap := 3
	f := newPaidFixture(t, 10_000, func(c *voting.CampaignSnapshot) { c.Rules.PaidVotesPerPeriod = &cap })
	mustCast(t, f.store, f.paid("p1", 2))
	if res := mustCast(t, f.store, f.paid("p2", 2)); res.Rejection != voting.RejectQuotaExceeded {
		t.Fatalf("over cap: %+v", res)
	}
	if res := mustCast(t, f.store, f.paid("p3", 1)); res.Outcome != voting.OutcomeAccepted {
		t.Fatalf("within cap: %+v", res)
	}
}

func TestPaidVotesUnavailableWithoutCreditService(t *testing.T) {
	f := newFixture(t, paidRules)
	cmd := f.cmd("x", "k", 0, 1)
	cmd.VoteType = voting.VotePaid
	if _, err := f.store.CastVote(context.Background(), cmd); !errors.Is(err, voting.ErrPaidVotingUnavailable) {
		t.Fatalf("err = %v", err)
	}
}
