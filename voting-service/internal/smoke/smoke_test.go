//go:build smoke

// Package smoke runs the full Votee flow against running services:
// campaign-service, credit-service, voting-api and the voting-worker processes
// (outbox-relay, ranking-projector, campaign-sync, finalizer, attempt-sweeper).
//
//	go test -tags smoke -count=1 -v ./internal/smoke
package smoke

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"testing"
	"time"

	"github.com/google/uuid"
)

func env(k, d string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return d
}

var (
	campaignURL = env("SMOKE_CAMPAIGN_URL", "http://localhost:8081")
	creditURL   = env("SMOKE_CREDIT_URL", "http://localhost:8082")
	voteURL     = env("SMOKE_VOTE_URL", "http://127.0.0.1:8080")
	internalURL = env("SMOKE_VOTE_INTERNAL_URL", "http://127.0.0.1:8090")
)

type resp struct {
	status int
	body   map[string]any
	raw    string
}

func call(t *testing.T, method, url string, body any, headers map[string]string) resp {
	t.Helper()
	var r io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		r = bytes.NewReader(b)
	}
	req, _ := http.NewRequest(method, url, r)
	req.Header.Set("Content-Type", "application/json")
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("%s %s: %v", method, url, err)
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(res.Body)
	out := resp{status: res.StatusCode, raw: string(raw)}
	_ = json.Unmarshal(raw, &out.body)
	return out
}

func eventually(t *testing.T, what string, timeout time.Duration, fn func() bool) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for !fn() {
		if time.Now().After(deadline) {
			t.Fatalf("timed out waiting for %s", what)
		}
		time.Sleep(300 * time.Millisecond)
	}
}

func str(m map[string]any, path ...string) string {
	var cur any = m
	for _, p := range path {
		mm, _ := cur.(map[string]any)
		cur = mm[p]
	}
	return fmt.Sprint(cur)
}

func num(m map[string]any, key string) float64 {
	f, _ := m[key].(float64)
	return f
}

func TestFullFlow(t *testing.T) {
	now := time.Now().UTC()
	// 1. campaign-service: create and schedule.
	created := call(t, "POST", campaignURL+"/v1/campaigns", map[string]any{
		"name": "Smoke " + uuid.NewString()[:8], "starts_at": now.Add(-5 * time.Second), "ends_at": now.Add(10 * time.Minute),
		"timezone": "Asia/Ho_Chi_Minh",
		"rules": map[string]any{"free_votes_per_period": 5, "quota_period": "DAY", "max_votes_per_request": 5,
			"free_vote_points": 1, "paid_vote_price": 100, "paid_vote_points": 10, "paid_votes_per_period": 10},
		"candidates": []string{"Alpha", "Beta"},
	}, nil)
	if created.status != 201 {
		t.Fatalf("create campaign: %d %s", created.status, created.raw)
	}
	campaignID := str(created.body, "campaign_id")
	cands := created.body["candidates"].([]any)
	alpha := cands[0].(map[string]any)["candidate_id"].(string)
	beta := cands[1].(map[string]any)["candidate_id"].(string)
	if r := call(t, "POST", campaignURL+"/v1/campaigns/"+campaignID+"/schedule", nil, nil); r.status != 200 {
		t.Fatalf("schedule: %d %s", r.status, r.raw)
	}
	t.Logf("campaign %s", campaignID)

	votePath := voteURL + "/v1/campaigns/" + campaignID + "/votes"
	vote := func(actor, key, candidate, voteType string, count int) resp {
		return call(t, "POST", votePath, map[string]any{"candidate_id": candidate, "vote_count": count, "vote_type": voteType},
			map[string]string{"X-Actor-Id": actor, "Idempotency-Key": key})
	}

	// 2. The same key is retried until campaign-sync delivered the snapshot: 404s are not stored.
	eventually(t, "campaign snapshot in voting-service", 30*time.Second, func() bool {
		return vote("fan-1", "first", alpha, "FREE", 2).status == 201
	})
	if r := vote("fan-1", "first", alpha, "FREE", 2); r.status != 201 {
		t.Fatalf("replay: %d", r.status)
	}
	vote("fan-2", "a", beta, "FREE", 3)
	if r := vote("fan-2", "b", beta, "FREE", 3); str(r.body, "error", "code") != "QUOTA_EXCEEDED" {
		t.Fatalf("free quota: %d %s", r.status, r.raw)
	}

	// 3. credit-service: grant (simulated payment), then a paid vote through the saga.
	payer := "payer-" + uuid.NewString()[:8]
	if r := call(t, "POST", creditURL+"/v1/accounts/"+payer+"/campaigns/"+campaignID+"/grants", map[string]any{"amount": 1000, "payment_reference": "pay-" + payer}, nil); r.status != 200 {
		t.Fatalf("grant: %d %s", r.status, r.raw)
	}
	paid := vote(payer, "paid-1", beta, "PAID", 3)
	if paid.status != 201 || num(paid.body, "points") != 30 {
		t.Fatalf("paid vote: %d %s", paid.status, paid.raw)
	}
	eventually(t, "credit capture", 30*time.Second, func() bool {
		a := call(t, "GET", creditURL+"/v1/accounts/"+payer+"/campaigns/"+campaignID, nil, nil).body
		return num(a, "available") == 700 && num(a, "reserved") == 0
	})
	poor := "poor-" + uuid.NewString()[:8]
	call(t, "POST", creditURL+"/v1/accounts/"+poor+"/campaigns/"+campaignID+"/grants", map[string]any{"amount": 150, "payment_reference": "pay-" + poor}, nil)
	if r := vote(poor, "paid-x", alpha, "PAID", 2); str(r.body, "error", "code") != "INSUFFICIENT_CREDIT" {
		t.Fatalf("insufficient: %d %s", r.status, r.raw)
	}

	// 4. Live ranking: Beta 3 + 30 = 33, Alpha 2.
	eventually(t, "live ranking", 30*time.Second, func() bool {
		r := call(t, "GET", voteURL+"/v1/campaigns/"+campaignID+"/ranking", nil, nil)
		s, _ := r.body["standings"].([]any)
		return len(s) == 2 && num(s[0].(map[string]any), "points") == 33 && num(s[1].(map[string]any), "points") == 2
	})

	// 5. End early → closing barrier → FINALIZING → final tally → FINALIZED.
	// campaign-service activates a SCHEDULED campaign on its scheduler tick; END is only valid once ACTIVE.
	eventually(t, "campaign active", 10*time.Second, func() bool {
		return str(call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID, nil, nil).body, "status") == "ACTIVE"
	})
	if r := call(t, "POST", campaignURL+"/v1/campaigns/"+campaignID+"/end", map[string]any{"reason": "smoke test"}, nil); r.status != 200 {
		t.Fatalf("end: %d %s", r.status, r.raw)
	}
	// A manual END reaches Voting Core asynchronously (ADR-0005): probes may still be accepted
	// for a moment. Such votes are legitimate and must appear in the final tally.
	lateAccepted := 0
	eventually(t, "votes rejected after end", 30*time.Second, func() bool {
		r := vote("late-"+uuid.NewString()[:8], uuid.NewString(), alpha, "FREE", 1)
		if r.status == 201 {
			lateAccepted++
		}
		return str(r.body, "error", "code") == "CAMPAIGN_NOT_ACCEPTING_VOTES"
	})
	t.Logf("votes accepted between END and its arrival in Voting Core: %d", lateAccepted)
	var checksum string
	eventually(t, "FINALIZED", 60*time.Second, func() bool {
		c := call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID, nil, nil).body
		checksum = str(c, "final_tally_checksum")
		return str(c, "status") == "FINALIZED"
	})
	final := call(t, "GET", voteURL+"/v1/campaigns/"+campaignID+"/ranking?kind=final", nil, nil)
	if final.status != 200 || str(final.body, "checksum") != checksum || num(final.body, "tally_version") != 1 {
		t.Fatalf("final ranking %d %s (campaign-service checksum %s)", final.status, final.raw, checksum)
	}

	// 6. Correction: invalidating the paid vote produces tally v2, recorded by campaign-service.
	voteID := str(paid.body, "vote_id")
	inv := call(t, "POST", internalURL+"/internal/v1/votes/"+voteID+"/invalidate", map[string]any{"reason": "chargeback"}, nil)
	if inv.status != 200 {
		t.Fatalf("invalidate: %d %s", inv.status, inv.raw)
	}
	eventually(t, "corrected tally in campaign-service", 30*time.Second, func() bool {
		return num(call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID, nil, nil).body, "final_tally_version") == 2
	})
	final = call(t, "GET", voteURL+"/v1/campaigns/"+campaignID+"/ranking?kind=final", nil, nil)
	points := map[string]float64{}
	for _, row := range final.body["standings"].([]any) {
		m := row.(map[string]any)
		points[str(m, "candidate_id")] = num(m, "points")
	}
	if num(final.body, "tally_version") != 2 || points[beta] != 3 || points[alpha] != float64(2+lateAccepted) {
		t.Fatalf("v2 standings %s (late accepted %d)", final.raw, lateAccepted)
	}
	transitions := call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID+"/transitions", nil, nil)
	t.Logf("transitions: %s", transitions.raw)
}
