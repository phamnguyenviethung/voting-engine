//go:build smoke

// Package smoke runs the full Votee flow against running services:
// identity-service, campaign-service, payment-service, credit-service, voting-api and the voting-worker processes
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
	identityURL = env("SMOKE_IDENTITY_URL", "http://localhost:8083")
	campaignURL = env("SMOKE_CAMPAIGN_URL", "http://localhost:8081")
	creditURL   = env("SMOKE_CREDIT_URL", "http://localhost:8082")
	paymentURL  = env("SMOKE_PAYMENT_URL", "http://localhost:8084")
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

// account registers a new account and logs in; the credit account id is the token subject.
type account struct{ id, token string }

func newAccount(t *testing.T) account {
	t.Helper()
	email := "smoke-" + uuid.NewString() + "@example.com"
	password := "smoke-password-" + uuid.NewString()[:8]
	if r := call(t, "POST", identityURL+"/v1/accounts", map[string]any{"email": email, "password": password}, nil); r.status != 201 {
		t.Fatalf("register: %d %s", r.status, r.raw)
	}
	r := call(t, "POST", identityURL+"/v1/auth/login", map[string]any{"email": email, "password": password}, nil)
	if r.status != 200 {
		t.Fatalf("login: %d %s", r.status, r.raw)
	}
	reg := call(t, "GET", identityURL+"/v1/accounts/me", nil, map[string]string{"Authorization": "Bearer " + str(r.body, "access_token")})
	return account{id: str(reg.body, "subject"), token: str(r.body, "access_token")}
}

// adminHeaders logs in the bootstrap administrator (make run-identity creates it).
func adminHeaders(t *testing.T) map[string]string {
	t.Helper()
	r := call(t, "POST", identityURL+"/v1/auth/login", map[string]any{
		"email":    env("SMOKE_ADMIN_EMAIL", "admin@votee.local"),
		"password": env("SMOKE_ADMIN_PASSWORD", "admin-password-change-me"),
	}, nil)
	if r.status != 200 {
		t.Fatalf("admin login: %d %s (is identity-service running via `make run-identity`?)", r.status, r.raw)
	}
	return map[string]string{"Authorization": "Bearer " + str(r.body, "access_token")}
}

// buyCredit plays a purchase: the admin sells a package, the account orders it, the (fake) provider
// confirms payment, and PaymentConfirmed reaches credit-service through Kafka. It returns once credit
// shows up. There is no other way to get credit.
func buyCredit(t *testing.T, admin map[string]string, campaignID string, buyer account, credits int) {
	t.Helper()
	pkg := call(t, "POST", campaignURL+"/v1/campaigns/"+campaignID+"/packages",
		map[string]any{"name": fmt.Sprintf("%d credits", credits), "price": credits * 100, "currency": "VND", "credits": credits}, admin)
	if pkg.status != 201 {
		t.Fatalf("create package: %d %s", pkg.status, pkg.raw)
	}
	auth := map[string]string{"Authorization": "Bearer " + buyer.token}
	order := call(t, "POST", paymentURL+"/v1/orders", map[string]any{"campaign_id": campaignID, "package_id": str(pkg.body, "package_id")}, auth)
	if order.status != 201 || str(order.body, "state") != "PENDING" {
		t.Fatalf("create order: %d %s", order.status, order.raw)
	}
	orderID := str(order.body, "order_id")
	if r := call(t, "POST", paymentURL+"/internal/v1/fake-provider/orders/"+orderID+"/succeed", nil, nil); r.status != 200 {
		t.Fatalf("provider confirms payment: %d %s", r.status, r.raw)
	}
	eventually(t, "credit granted from PaymentConfirmed", 30*time.Second, func() bool {
		a := call(t, "GET", creditURL+"/v1/accounts/"+buyer.id+"/campaigns/"+campaignID, nil, nil)
		return a.status == 200 && num(a.body, "available") == float64(credits)
	})
}

func guestToken(t *testing.T) string {
	t.Helper()
	r := call(t, "POST", identityURL+"/v1/auth/guest", nil, nil)
	if r.status != 200 {
		t.Fatalf("guest: %d %s", r.status, r.raw)
	}
	return str(r.body, "access_token")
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
	admin := adminHeaders(t)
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
	if r := call(t, "POST", campaignURL+"/v1/campaigns/"+campaignID+"/schedule", nil, admin); r.status != 200 {
		t.Fatalf("schedule: %d %s", r.status, r.raw)
	}
	t.Logf("campaign %s", campaignID)

	votePath := voteURL + "/v1/campaigns/" + campaignID + "/votes"
	vote := func(token, key, candidate, voteType string, count int) resp {
		return call(t, "POST", votePath, map[string]any{"candidate_id": candidate, "vote_count": count, "vote_type": voteType},
			map[string]string{"Authorization": "Bearer " + token, "Idempotency-Key": key})
	}
	fan1, fan2, payer, poor := newAccount(t), newAccount(t), newAccount(t), newAccount(t)

	// 2. The same key is retried until campaign-sync delivered the snapshot: 404s are not stored.
	eventually(t, "campaign snapshot in voting-service", 30*time.Second, func() bool {
		return vote(fan1.token, "first", alpha, "FREE", 2).status == 201
	})
	if r := vote(fan1.token, "first", alpha, "FREE", 2); r.status != 201 {
		t.Fatalf("replay: %d", r.status)
	}
	vote(fan2.token, "a", beta, "FREE", 3)
	if r := vote(fan2.token, "b", beta, "FREE", 3); str(r.body, "error", "code") != "QUOTA_EXCEEDED" {
		t.Fatalf("free quota: %d %s", r.status, r.raw)
	}

	// Guests cannot vote in a campaign with paid votes (ADR-0010).
	if r := vote(guestToken(t), "guest-1", alpha, "FREE", 1); r.status != 403 || str(r.body, "error", "code") != "ACCOUNT_REQUIRED" {
		t.Fatalf("guest in a paid campaign: %d %s", r.status, r.raw)
	}

	// 3. payment-service → credit-service: buy credit (the only way to get it), then a paid vote through the saga.
	buyCredit(t, admin, campaignID, payer, 1000)
	paid := vote(payer.token, "paid-1", beta, "PAID", 3)
	if paid.status != 201 || num(paid.body, "points") != 30 {
		t.Fatalf("paid vote: %d %s", paid.status, paid.raw)
	}
	eventually(t, "credit capture", 30*time.Second, func() bool {
		a := call(t, "GET", creditURL+"/v1/accounts/"+payer.id+"/campaigns/"+campaignID, nil, nil).body
		return num(a, "available") == 700 && num(a, "reserved") == 0
	})
	buyCredit(t, admin, campaignID, poor, 150)
	if r := vote(poor.token, "paid-x", alpha, "PAID", 2); str(r.body, "error", "code") != "INSUFFICIENT_CREDIT" {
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
		return str(call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID, nil, admin).body, "status") == "ACTIVE"
	})
	if r := call(t, "POST", campaignURL+"/v1/campaigns/"+campaignID+"/end", map[string]any{"reason": "smoke test"}, admin); r.status != 200 {
		t.Fatalf("end: %d %s", r.status, r.raw)
	}
	// A manual END reaches Voting Core asynchronously (ADR-0005): probes may still be accepted
	// for a moment. Such votes are legitimate and must appear in the final tally.
	lateAccepted := 0
	late := newAccount(t) // a single account: a closed campaign answers before its quota is looked at
	eventually(t, "votes rejected after end", 30*time.Second, func() bool {
		r := vote(late.token, uuid.NewString(), alpha, "FREE", 1)
		if r.status == 201 {
			lateAccepted++
		}
		return str(r.body, "error", "code") == "CAMPAIGN_NOT_ACCEPTING_VOTES"
	})
	t.Logf("votes accepted between END and its arrival in Voting Core: %d", lateAccepted)
	var checksum string
	eventually(t, "FINALIZED", 60*time.Second, func() bool {
		c := call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID, nil, admin).body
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
		return num(call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID, nil, admin).body, "final_tally_version") == 2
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
	transitions := call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID+"/transitions", nil, admin)
	t.Logf("transitions: %s", transitions.raw)
}
