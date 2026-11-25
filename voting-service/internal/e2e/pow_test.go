package e2e

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/asn"
	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/httpapi"
	"github.com/votee/voting-service/internal/pow"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

// memGuard and countingLimiter stand in for Redis.
type memGuard struct {
	mu   sync.Mutex
	seen map[string]bool
}

func (g *memGuard) FirstUse(_ context.Context, id string, _ time.Time) (bool, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.seen[id] {
		return false, nil
	}
	g.seen[id] = true
	return true, nil
}

type countingLimiter struct {
	mu    sync.Mutex
	limit int
	n     map[string]int
}

func (l *countingLimiter) Allow(_ context.Context, key string) (bool, time.Duration, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.n[key]++
	return l.n[key] <= l.limit, time.Minute, nil
}

// TestProofOfWorkOverHTTP covers ADR-0018: votes from a hosting provider's network, or from a network that is busy
// this minute, must carry a solved challenge; a challenge works once; the ASN travels with the signals.
func TestProofOfWorkOverHTTP(t *testing.T) {
	db, err := asn.LoadFile("../asn/testdata/ip2asn-sample.tsv", asn.DefaultClassifier())
	if err != nil {
		t.Fatal(err)
	}
	store := pgstore.New(pool)
	const ipHeader = "X-Test-Client-Ip"
	gate := &httpapi.PowGate{Issuer: pow.NewIssuer([]byte("e2e-pow"), 8, time.Minute), Guard: &memGuard{seen: map[string]bool{}},
		NetworkLimiter: &countingLimiter{limit: 2, n: map[string]int{}}}
	srv := httptest.NewServer(httpapi.NewRouter(httpapi.Deps{Auth: issuer.Verifier(), Votes: app.New(store, store), Ready: store,
		Signals: &httpapi.SignalSource{Secret: []byte("e2e-signals"), ClientIPHeader: ipHeader, ASN: db}, Pow: gate}))
	defer srv.Close()
	internal := httptest.NewServer(httpapi.NewInternalRouter(httpapi.InternalDeps{Snapshots: store, Token: internalToken}))
	defer internal.Close()
	c := client{t: t, base: srv.URL}
	ic := client{t: t, base: internal.URL, token: internalToken}

	campaign, candidate := uuid.New(), uuid.New()
	snapshot := fmt.Sprintf(`{"status":"ACTIVE","starts_at":%q,"ends_at":%q,"timezone":"UTC","snapshot_version":1,"rule_set_version":1,
		"rules":{"free_votes_per_period":10,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1},
		"candidates":[{"candidate_id":%q,"status":"ACTIVE"}]}`,
		time.Now().Add(-time.Hour).UTC().Format(time.RFC3339), time.Now().Add(time.Hour).UTC().Format(time.RFC3339), candidate)
	if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+campaign.String(), snapshot, nil); r.status != 200 {
		t.Fatalf("seed: %d %v", r.status, r.body)
	}
	vote := func(actor, ip string, extra map[string]string) response {
		h := map[string]string{"Authorization": bearer(issuer.Account(actor)), "Idempotency-Key": uuid.NewString(), ipHeader: ip}
		for k, v := range extra {
			h[k] = v
		}
		return c.do(http.MethodPost, "/v1/campaigns/"+campaign.String()+"/votes", fmt.Sprintf(`{"candidate_id":%q}`, candidate), h)
	}
	solved := func(r response) map[string]string {
		t.Helper()
		raw, _ := json.Marshal(r.body["pow"])
		var ch pow.Challenge
		if err := json.Unmarshal(raw, &ch); err != nil || ch.Token == "" || ch.Difficulty != 8 {
			t.Fatalf("428 must carry a challenge: %v", r.body)
		}
		return map[string]string{httpapi.HeaderPowChallenge: ch.Token, httpapi.HeaderPowNonce: pow.Solve(ch)}
	}

	// A hosting network (AMAZON in the sample database) must prove work.
	cloud := "cloud-" + uuid.NewString()[:8]
	first := vote(cloud, "3.5.140.2", nil)
	if first.status != http.StatusPreconditionRequired || errCode(first) != "POW_REQUIRED" {
		t.Fatalf("hosting network without proof: %d %v", first.status, first.body)
	}
	proof := solved(first)
	if r := vote(cloud, "3.5.140.2", proof); r.status != http.StatusCreated {
		t.Fatalf("hosting network with proof: %d %v", r.status, r.body)
	}
	if r := vote(cloud, "3.5.140.2", proof); r.status != http.StatusPreconditionRequired {
		t.Fatalf("a challenge works once: %d %v", r.status, r.body)
	}
	bad := map[string]string{httpapi.HeaderPowChallenge: proof[httpapi.HeaderPowChallenge], httpapi.HeaderPowNonce: "not-the-nonce"}
	if r := vote(cloud, "3.5.140.2", bad); r.status != http.StatusPreconditionRequired {
		t.Fatalf("a wrong nonce: %d %v", r.status, r.body)
	}

	// An access network votes freely until it is busy (2 a minute in this test), then must prove work.
	for i := range 2 {
		if r := vote(fmt.Sprintf("home-%s-%d", campaign.String()[:8], i), "27.72.1.9", nil); r.status != http.StatusCreated {
			t.Fatalf("home network vote %d: %d %v", i, r.status, r.body)
		}
	}
	busy := vote("home-busy-"+uuid.NewString()[:8], "27.72.1.200", nil)
	if busy.status != http.StatusPreconditionRequired {
		t.Fatalf("a busy network: %d %v", busy.status, busy.body)
	}
	if r := vote("home-busy-"+uuid.NewString()[:8], "27.72.1.200", solved(busy)); r.status != http.StatusCreated {
		t.Fatalf("a busy network with proof: %d %v", r.status, r.body)
	}

	if r := c.do(http.MethodGet, "/v1/pow/challenge", "", nil); r.status != 200 || r.body["difficulty"] != float64(8) {
		t.Fatalf("challenge endpoint: %d %v", r.status, r.body)
	}

	var raw []byte
	if err := pool.QueryRow(context.Background(), `SELECT payload FROM voting.outbox_event
		WHERE event_type = $1 AND payload ->> 'actor_id' = $2`, events.TypeVoteSignalsRecorded, cloud).Scan(&raw); err != nil {
		t.Fatal(err)
	}
	var s events.VoteSignalsRecordedV1
	if err := json.Unmarshal(raw, &s); err != nil || s.ASN != 16509 || !s.HostingNetwork {
		t.Fatalf("signals carry the ASN: %s", raw)
	}
}
