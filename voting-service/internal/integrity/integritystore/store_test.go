package integritystore_test

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"os"
	"slices"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/integrity"
	"github.com/votee/voting-service/internal/integrity/integritystore"
	"github.com/votee/voting-service/internal/platform/postgres"
	"github.com/votee/voting-service/internal/platform/testdb"
)

var pool *pgxpool.Pool

func TestMain(m *testing.M) {
	flag.Parse()
	if testing.Short() {
		fmt.Println("skipping PostgreSQL integration tests in -short mode")
		os.Exit(0)
	}
	os.Exit(run(m))
}

func run(m *testing.M) int {
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	db, err := testdb.Create(ctx)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	defer db.Drop()
	pool, err = postgres.NewPool(ctx, db.URL, "integrity-test", 10)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	defer pool.Close()
	return m.Run()
}

type builder struct {
	campaign uuid.UUID
	signals  []events.VoteSignalsRecordedV1
}

func (b *builder) add(actor, actorType string, created *time.Time, candidate uuid.UUID, network string, at time.Time) {
	b.signals = append(b.signals, events.VoteSignalsRecordedV1{
		VoteID: uuid.New(), CampaignID: b.campaign, CandidateID: candidate, ActorID: actor, ActorType: actorType,
		AccountCreatedAt: created, VoteType: "FREE", VoteCount: 1, Points: 1, AcceptedAt: at, NetworkKey: network,
		UserAgentFamily: "chrome",
	})
}

func rules(cases []integrity.Case) map[integrity.Rule][]integrity.Case {
	out := map[integrity.Rule][]integrity.Case{}
	for _, c := range cases {
		out[c.Rule] = append(out[c.Rule], c)
	}
	return out
}

func TestDetectorsOpenCasesAndKeepDecidedOnes(t *testing.T) {
	ctx := context.Background()
	store := integritystore.New(pool)
	b := &builder{campaign: uuid.New()}
	alpha, beta, gamma := uuid.New(), uuid.New(), uuid.New()
	base := time.Date(2026, 11, 25, 12, 0, 0, 0, time.UTC)

	// Background: 40 independent fans on their own networks, voting at irregular intervals for about 2 hours.
	for i := range 40 {
		cand := []uuid.UUID{alpha, alpha, beta, gamma}[i%4]
		at := base.Add(time.Duration(i) * time.Second)
		for w := range 24 {
			b.add(fmt.Sprintf("fan-%d", i), "ACCOUNT", nil, cand, fmt.Sprintf("net-fan-%d", i), at)
			at = at.Add(2*time.Minute + time.Duration((i*37+w*53)%17)*30*time.Second)
		}
	}
	// A farm: 15 accounts behind one network, all for gamma.
	for i := range 15 {
		b.add(fmt.Sprintf("farm-%d", i), "ACCOUNT", nil, gamma, "net-farm", base.Add(time.Duration(i)*time.Minute))
	}
	// A scheduled script: one vote every 60 s, 12 times, from its own network.
	for i := range 12 {
		b.add("cron-bot", "ACCOUNT", nil, beta, "net-bot", base.Add(time.Duration(i)*time.Minute))
	}
	// A cohort: 12 accounts registered within 10 minutes, voting for beta within the hour, each from its own network.
	registered := time.Date(2026, 11, 25, 12, 30, 0, 0, time.UTC)
	for i := range 12 {
		created := registered.Add(time.Duration(i*20) * time.Second)
		b.add(fmt.Sprintf("new-%d", i), "ACCOUNT", &created, beta, fmt.Sprintf("net-new-%d", i), created.Add(5*time.Minute))
	}
	// A spike: 120 extra points for beta in one 5-minute window.
	spike := base.Add(90*time.Minute + time.Minute)
	for i := range 120 {
		b.add(fmt.Sprintf("spike-%d", i), "ACCOUNT", nil, beta, fmt.Sprintf("net-spike-%d", i), spike.Add(time.Duration(i)*time.Second))
	}
	if err := store.RecordSignals(ctx, b.signals); err != nil {
		t.Fatal(err)
	}
	if err := store.RecordSignals(ctx, b.signals[:10]); err != nil { // redelivery is ignored
		t.Fatal(err)
	}

	thresholds := integrity.DefaultThresholds()
	thresholds.SpikeWindowPoints = 20 // the background above is ~30 points per window
	n, err := store.Scan(ctx, b.campaign, thresholds)
	if err != nil {
		t.Fatal(err)
	}
	cases, err := store.ListCases(ctx, b.campaign, integrity.CaseOpen)
	if err != nil {
		t.Fatal(err)
	}
	if n != len(cases) {
		t.Fatalf("touched %d, listed %d", n, len(cases))
	}
	byRule := rules(cases)

	if got := byRule[integrity.RuleNetworkConcentration]; len(got) != 1 || got[0].SubjectKey != "NETWORK:net-farm" || got[0].MemberCount != 15 {
		t.Fatalf("network concentration: %+v", got)
	}
	if got := byRule[integrity.RuleRegularInterval]; len(got) != 1 || got[0].SubjectKey != "ACTOR:cron-bot" {
		t.Fatalf("regular interval: %+v", got)
	}
	if got := byRule[integrity.RuleNewAccountCohort]; len(got) != 1 || got[0].MemberCount != 12 {
		t.Fatalf("cohort: %+v", got)
	}
	spikes := byRule[integrity.RuleCandidateShareSpike]
	if len(spikes) == 0 || spikes[0].MemberCount != 0 {
		t.Fatalf("spike: %+v", spikes)
	}
	var ev map[string]any
	if err := json.Unmarshal(spikes[0].Evidence, &ev); err != nil || ev["candidate_id"] != beta.String() {
		t.Fatalf("spike evidence: %s", spikes[0].Evidence)
	}
	for _, c := range cases {
		if c.Score < 0 || c.Score > 100 {
			t.Fatalf("score out of range: %+v", c)
		}
		if c.SubjectKey == "NETWORK:net-fan-0" {
			t.Fatal("ordinary fans must not open cases")
		}
	}

	// Decide the network case; a later scan refreshes open cases and leaves the decided one alone.
	farm := byRule[integrity.RuleNetworkConcentration][0]
	votes := &fakeVotes{}
	reviewer := integrity.NewReviewer(store, votes, thresholds)
	decided, err := reviewer.Decide(ctx, farm.CaseID, integrity.Decision{Confirm: true, Reason: "15 accounts behind one network", DecidedBy: "op-1"})
	if err != nil || decided.Status != integrity.CaseConfirmed || decided.DecidedBy != "op-1" || decided.DecidedAt == nil {
		t.Fatalf("decide: %+v %v", decided, err)
	}
	if len(votes.blocked) != 15 || !slices.Contains(votes.blocked, "farm-3") {
		t.Fatalf("a confirmation blocks the members: %v", votes.blocked)
	}
	if len(votes.invalidated) != 15 || !slices.Contains(votes.actors, "farm-3") {
		t.Fatalf("a confirmation invalidates the members' votes: %d %v", len(votes.invalidated), votes.actors)
	}
	if _, err := reviewer.Decide(ctx, farm.CaseID, integrity.Decision{Reason: "again", DecidedBy: "op-2"}); !errors.Is(err, integrity.ErrCaseAlreadyDecided) {
		t.Fatalf("second decision: %v", err)
	}
	if _, err := reviewer.Decide(ctx, farm.CaseID, integrity.Decision{}); !errors.Is(err, integrity.ErrInvalidDecision) {
		t.Fatalf("a decision needs a reason and a reviewer: %v", err)
	}

	more := &builder{campaign: b.campaign}
	for i := 15; i < 20; i++ {
		more.add(fmt.Sprintf("farm-%d", i), "ACCOUNT", nil, gamma, "net-farm", base.Add(time.Duration(i)*time.Minute))
	}
	if err := store.RecordSignals(ctx, more.signals); err != nil {
		t.Fatal(err)
	}
	if _, err := store.Scan(ctx, b.campaign, thresholds); err != nil {
		t.Fatal(err)
	}
	after, err := store.GetCase(ctx, farm.CaseID)
	if err != nil || after.Status != integrity.CaseConfirmed || len(after.Members) != 15 {
		t.Fatalf("a decided case is never changed by a scan: %+v %v", after, err)
	}

	other := byRule[integrity.RuleRegularInterval][0]
	dismissed, err := reviewer.Decide(ctx, other.CaseID, integrity.Decision{Reason: "a fan with an alarm clock", DecidedBy: "op-1"})
	if err != nil || dismissed.Status != integrity.CaseDismissed || dismissed.Invalidated != 0 {
		t.Fatalf("dismiss: %+v %v", dismissed, err)
	}
	if _, err := store.GetCase(ctx, uuid.New()); !errors.Is(err, integrity.ErrCaseNotFound) {
		t.Fatalf("unknown case: %v", err)
	}
}

func TestHostingNetworksOpenACase(t *testing.T) {
	ctx := context.Background()
	store := integritystore.New(pool)
	b := &builder{campaign: uuid.New()}
	cand := uuid.New()
	for i := range 4 {
		b.add(fmt.Sprintf("vps-%d", i), "ACCOUNT", nil, cand, fmt.Sprintf("n-%d", i), time.Now())
		b.signals[len(b.signals)-1].ASN, b.signals[len(b.signals)-1].HostingNetwork = 16509, true
	}
	b.add("home", "ACCOUNT", nil, cand, "n-home", time.Now())
	b.signals[len(b.signals)-1].ASN = 7552
	if err := store.RecordSignals(ctx, b.signals); err != nil {
		t.Fatal(err)
	}
	if _, err := store.Scan(ctx, b.campaign, integrity.DefaultThresholds()); err != nil {
		t.Fatal(err)
	}
	cases, err := store.ListCases(ctx, b.campaign, integrity.CaseOpen)
	if err != nil {
		t.Fatal(err)
	}
	if len(cases) != 1 || cases[0].Rule != integrity.RuleHostingNetwork || cases[0].SubjectKey != "ASN:16509" || cases[0].MemberCount != 4 {
		t.Fatalf("hosting case: %+v", cases)
	}
}

func TestPurgeDeletesOnlyOldSignals(t *testing.T) {
	ctx := context.Background()
	store := integritystore.New(pool)
	b := &builder{campaign: uuid.New()}
	for i := range 5 {
		b.add(fmt.Sprintf("a-%d", i), "ACCOUNT", nil, uuid.New(), "n", time.Now())
	}
	if err := store.RecordSignals(ctx, b.signals); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `UPDATE integrity.vote_signal SET recorded_at = now() - interval '100 days'
		WHERE campaign_id = $1 AND actor_id IN ('a-0', 'a-1')`, b.campaign); err != nil {
		t.Fatal(err)
	}
	n, err := store.PurgeSignals(ctx, time.Now().Add(-90*24*time.Hour), 1)
	if err != nil || n != 2 {
		t.Fatalf("purged %d (%v)", n, err)
	}
	var left int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM integrity.vote_signal WHERE campaign_id = $1`, b.campaign).Scan(&left); err != nil || left != 3 {
		t.Fatalf("left %d (%v)", left, err)
	}
}

// fakeVotes stands in for Voting Core: one vote per member signal of the farm.
type fakeVotes struct {
	blocked     []string
	actors      []string
	invalidated []uuid.UUID
}

func (f *fakeVotes) BlockActors(_ context.Context, _ uuid.UUID, actors []string, reason string) error {
	if reason == "" {
		return errors.New("reason required")
	}
	f.blocked = actors
	return nil
}

func (f *fakeVotes) ActorVoteIDs(_ context.Context, _ uuid.UUID, actors []string) ([]uuid.UUID, error) {
	f.actors = actors
	ids := make([]uuid.UUID, len(actors))
	for i := range ids {
		ids[i] = uuid.New()
	}
	return ids, nil
}

func (f *fakeVotes) InvalidateVotes(_ context.Context, _ uuid.UUID, ids []uuid.UUID, by, reason string) (int, error) {
	if by == "" || reason == "" {
		return 0, errors.New("who and reason required")
	}
	f.invalidated = append(f.invalidated, ids...)
	return len(ids), nil
}
