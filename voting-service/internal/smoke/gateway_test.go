//go:build smoke

package smoke

import (
	"encoding/json"
	"net/http"
	"testing"
	"time"

	"github.com/google/uuid"
)

// TestGateway checks what only the gateway decides: what is public, what is closed and the CORS answers.
// That each public route reaches the right service is covered by TestFullFlow, which goes through the gateway when
// SMOKE_GATEWAY_URL is set.
//
//	SMOKE_GATEWAY_URL=http://localhost:8000 go test -tags smoke -count=1 -run TestGateway ./internal/smoke
func TestGateway(t *testing.T) {
	if gatewayURL == "" {
		t.Skip("SMOKE_GATEWAY_URL is not set")
	}
	id := uuid.NewString()

	t.Run("health", func(t *testing.T) {
		if r := call(t, "GET", gatewayURL+"/healthz", nil, nil); r.status != 200 || str(r.body, "status") != "ok" {
			t.Fatalf("healthz: %d %s", r.status, r.raw)
		}
	})

	t.Run("closed paths answer 404 in the common error shape", func(t *testing.T) {
		for _, c := range []struct{ method, path string }{
			{"POST", "/internal/v1/keys/rotate"},
			{"PUT", "/internal/v1/accounts/" + id + "/access"},
			{"POST", "/internal/v1/fake-provider/orders/" + id + "/succeed"},
			{"POST", "/internal/v1/orders/" + id + "/refund"},
			{"POST", "/internal/v1/refunds"},
			{"POST", "/internal/v1/reservations"},
			{"POST", "/internal/v1/votes/" + id + "/invalidate"},
			{"POST", "/v1/webhooks/fake"}, // the fake provider never calls from outside
			{"GET", "//internal/v1/campaigns/" + id + "/packages"},
			{"GET", "/v1/../internal/v1/campaigns/" + id + "/packages"},
			{"GET", "/actuator/health"},
			{"GET", "/swagger-ui/index.html"},
			{"GET", "/v3/api-docs"},
			{"GET", "/.well-known/jwks.json"},
			{"GET", "/v1/campaigns"},                     // there is no list endpoint
			{"DELETE", "/v1/campaigns/" + id},            // known path, method not offered
			{"GET", "/v1/campaigns/" + id + "/votes"},    // votes are POST only
			{"POST", "/v1/campaigns/" + id + "/ranking"}, // ranking is GET only
			{"GET", "/v1/accounts/" + id},                // not an endpoint
			{"GET", "/does/not/exist"},
		} {
			r := call(t, c.method, gatewayURL+c.path, nil, nil)
			if r.status != 404 || str(r.body, "error", "code") != "ROUTE_NOT_FOUND" {
				t.Errorf("%s %s: %d %s, want 404 ROUTE_NOT_FOUND", c.method, c.path, r.status, r.raw)
			}
		}
		// An escaped slash is refused outright: it could otherwise spell /internal in a way a service decodes.
		if r := call(t, "GET", gatewayURL+"/%2Finternal/v1/keys/rotate", nil, nil); r.status != 400 {
			t.Errorf("escaped slash: %d %s, want 400", r.status, r.raw)
		}
	})

	t.Run("CORS preflight", func(t *testing.T) {
		preflight := func(origin string) *http.Response {
			req, _ := http.NewRequest("OPTIONS", gatewayURL+"/v1/campaigns/"+id+"/votes", nil)
			req.Header.Set("Origin", origin)
			req.Header.Set("Access-Control-Request-Method", "POST")
			req.Header.Set("Access-Control-Request-Headers", "authorization,idempotency-key,content-type")
			res, err := http.DefaultClient.Do(req)
			if err != nil {
				t.Fatal(err)
			}
			res.Body.Close()
			return res
		}
		ok := preflight("http://localhost:5173")
		if ok.StatusCode != 200 || ok.Header.Get("Access-Control-Allow-Origin") != "http://localhost:5173" ||
			ok.Header.Get("Access-Control-Allow-Credentials") != "" {
			t.Errorf("allowed origin: %d %v", ok.StatusCode, ok.Header)
		}
		bad := preflight("http://evil.example")
		if bad.Header.Get("Access-Control-Allow-Origin") != "" || bad.StatusCode < 400 {
			t.Errorf("other origin: %d %v", bad.StatusCode, bad.Header)
		}
	})

	t.Run("proof-of-work challenges are public", func(t *testing.T) {
		r := call(t, "GET", gatewayURL+"/v1/pow/challenge", nil, nil)
		if r.status != 200 || str(r.body, "challenge") == "" || num(r.body, "difficulty") < 1 {
			t.Fatalf("challenge: %d %s", r.status, r.raw)
		}
	})

	t.Run("limits", func(t *testing.T) {
		big := map[string]any{"campaign_id": id, "package_id": id, "padding": string(make([]byte, 100_000))}
		if r := call(t, "POST", gatewayURL+"/v1/orders", big, nil); r.status != 413 || str(r.body, "error", "code") != "PAYLOAD_TOO_LARGE" {
			t.Errorf("oversized body: %d %.200s", r.status, r.raw)
		}
	})

	// Routes that check credentials or send codes have a per-client bucket of 30 a minute. The phone route
	// is used here because the rest of the smoke test does not need it: each route has its own bucket.
	t.Run("credential routes have a small per-client bucket", func(t *testing.T) {
		limited := false
		for i := 0; i < 31 && !limited; i++ {
			r := call(t, "POST", gatewayURL+"/v1/accounts/me/phone", map[string]any{"phone": "0912345678"}, nil)
			switch {
			case r.status == 429 && str(r.body, "error", "code") == "RATE_LIMITED":
				limited = true
			case r.status != 401:
				t.Fatalf("request %d: %d %s, want 401 from identity-service until the bucket is empty", i+1, r.status, r.raw)
			}
		}
		if !limited {
			t.Fatal("31 requests in a row were not rate limited")
		}
	})

	t.Run("OTP send routes have an even tighter per-client bucket", func(t *testing.T) {
		limited := false
		for i := 0; i < 11 && !limited; i++ {
			r := call(t, "POST", gatewayURL+"/v1/auth/password-reset/request", map[string]any{"email": "nobody@example.com"}, nil)
			switch {
			case r.status == 429 && str(r.body, "error", "code") == "RATE_LIMITED":
				limited = true
			case r.status != 202:
				t.Fatalf("request %d: %d %s, want 202 from identity-service until the bucket is empty", i+1, r.status, r.raw)
			}
		}
		if !limited {
			t.Fatal("11 requests in a row were not rate limited")
		}
	})

	t.Run("the package catalog is payment-service's", func(t *testing.T) {
		now := time.Now().UTC()
		admin := adminHeaders(t)
		created := call(t, "POST", campaignURL+"/v1/campaigns", map[string]any{
			"name": "Gateway " + id[:8], "starts_at": now.Add(time.Hour), "ends_at": now.Add(2 * time.Hour), "timezone": "Asia/Ho_Chi_Minh",
			"rules": map[string]any{"free_votes_per_period": 1, "quota_period": "DAY", "max_votes_per_request": 1,
				"free_vote_points": 1, "paid_vote_price": 100, "paid_vote_points": 10, "paid_votes_per_period": 10},
			"candidates": []string{"A", "B"},
		}, admin)
		if created.status != 201 {
			t.Fatalf("create campaign: %d %s", created.status, created.raw)
		}
		campaignID := str(created.body, "campaign_id")
		if r := call(t, "POST", campaignURL+"/v1/campaigns/"+campaignID+"/packages",
			map[string]any{"name": "100", "price": 10000, "currency": "VND", "credits": 100}, admin); r.status != 201 {
			t.Fatalf("create package: %d %s", r.status, r.raw)
		}
		// payment-service lists offers (no campaign_id, no active); campaign-service would list the full package.
		r := call(t, "GET", gatewayURL+"/v1/campaigns/"+campaignID+"/packages", nil,
			map[string]string{"Authorization": "Bearer " + newAccount(t).token})
		var offers []map[string]any
		if err := json.Unmarshal([]byte(r.raw), &offers); err != nil || r.status != 200 || len(offers) != 1 {
			t.Fatalf("catalog: %d %s (%v)", r.status, r.raw, err)
		}
		if _, full := offers[0]["campaign_id"]; full {
			t.Errorf("the catalog came from campaign-service: %s", r.raw)
		}
	})
}
