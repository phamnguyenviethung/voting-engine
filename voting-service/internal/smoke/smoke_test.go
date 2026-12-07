//go:build smoke

// Package smoke runs the full Votee flow against running services:
// identity-service, campaign-service, payment-service, credit-service, voting-api and the voting-worker processes
// (outbox-relay, ranking-projector, campaign-sync, finalizer, attempt-sweeper).
//
//	go test -tags smoke -count=1 -v ./internal/smoke
package smoke

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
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

// Public API calls go through the gateway when SMOKE_GATEWAY_URL is set, otherwise straight to each service.
// Internal endpoints (/internal/**) are never public, so they are always called on the service itself.
var (
	gatewayURL    = env("SMOKE_GATEWAY_URL", "")
	internalToken = env("VOTEE_INTERNAL_TOKEN", "dev-internal-token-change-me") // sent on /internal/** calls

	identityDirectURL = env("SMOKE_IDENTITY_URL", "http://localhost:8083")
	paymentDirectURL  = env("SMOKE_PAYMENT_URL", "http://localhost:8084")
	internalURL       = env("SMOKE_VOTE_INTERNAL_URL", "http://127.0.0.1:8090")
	mailpitURL        = env("SMOKE_MAILPIT_URL", "http://localhost:18025") // verification codes (make run-identity sends there)

	identityURL = publicURL("SMOKE_IDENTITY_URL", identityDirectURL)
	campaignURL = publicURL("SMOKE_CAMPAIGN_URL", "http://localhost:8081")
	creditURL   = publicURL("SMOKE_CREDIT_URL", "http://localhost:8082")
	paymentURL  = publicURL("SMOKE_PAYMENT_URL", paymentDirectURL)
	voteURL     = publicURL("SMOKE_VOTE_URL", "http://127.0.0.1:8080")
)

func publicURL(k, direct string) string {
	if gatewayURL != "" {
		return gatewayURL
	}
	return env(k, direct)
}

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
	if strings.Contains(url, "/internal/") {
		req.Header.Set("X-Votee-Internal-Token", internalToken)
	}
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
type account struct{ id, email, password, token string }

func newAccount(t *testing.T) account {
	t.Helper()
	email := "smoke-" + uuid.NewString() + "@example.com"
	password := "smoke-password-" + uuid.NewString()[:8]
	if r := call(t, "POST", identityURL+"/v1/accounts", map[string]any{"email": email, "password": password}, nil); r.status != 201 {
		t.Fatalf("register: %d %s", r.status, r.raw)
	}
	if r := call(t, "POST", identityURL+"/v1/auth/login", map[string]any{"email": email, "password": password}, nil); r.status != 403 ||
		str(r.body, "error", "code") != "EMAIL_NOT_VERIFIED" {
		t.Fatalf("login before verifying the email: %d %s", r.status, r.raw)
	}
	code := mailedCode(t, email)
	if r := call(t, "POST", identityURL+"/v1/accounts/email-verification", map[string]any{"email": email, "code": code}, nil); r.status != 204 {
		t.Fatalf("verify email: %d %s", r.status, r.raw)
	}
	r := call(t, "POST", identityURL+"/v1/auth/login", map[string]any{"email": email, "password": password}, nil)
	if r.status != 200 {
		t.Fatalf("login: %d %s", r.status, r.raw)
	}
	reg := call(t, "GET", identityURL+"/v1/accounts/me", nil, map[string]string{"Authorization": "Bearer " + str(r.body, "access_token")})
	return account{id: str(reg.body, "subject"), email: email, password: password, token: str(r.body, "access_token")}
}

// mailedCode reads the verification code identity-service mailed to the address, from Mailpit's API. The code is in
// the subject ("Votee verification code: 123456").
func mailedCode(t *testing.T, email string) string {
	return mailedCodeWithPrefix(t, email, "Votee verification code:")
}

func mailedCodeWithPrefix(t *testing.T, email, subjectPrefix string) string {
	t.Helper()
	var code string
	eventually(t, subjectPrefix+" for "+email, 15*time.Second, func() bool {
		r := call(t, "GET", mailpitURL+"/api/v1/search?query="+url.QueryEscape("to:\""+email+"\""), nil, nil)
		messages, _ := r.body["messages"].([]any)
		if r.status != 200 || len(messages) == 0 {
			return false
		}
		for _, m := range messages {
			subject, _ := m.(map[string]any)["Subject"].(string)
			if strings.HasPrefix(subject, subjectPrefix) {
				code = subject[strings.LastIndex(subject, " ")+1:]
				if len(code) == 6 {
					return true
				}
			}
		}
		return false
	})
	return code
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

// balance reads an account's credit in a campaign, as its owner.
func balance(t *testing.T, owner account, campaignID string) resp {
	t.Helper()
	return call(t, "GET", creditURL+"/v1/accounts/"+owner.id+"/campaigns/"+campaignID, nil,
		map[string]string{"Authorization": "Bearer " + owner.token})
}

// buyCredit plays a purchase: the admin sells a package, the account orders it, the (fake) provider
// confirms payment, and PaymentConfirmed reaches credit-service through Kafka. It returns once credit
// shows up. There is no other way to get credit.
type purchase struct{ orderID, packageID string }

func buyCredit(t *testing.T, admin map[string]string, campaignID string, buyer account, credits int) (p purchase) {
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
	if r := call(t, "POST", paymentDirectURL+"/internal/v1/fake-provider/orders/"+orderID+"/succeed", nil, nil); r.status != 200 {
		t.Fatalf("provider confirms payment: %d %s", r.status, r.raw)
	}
	eventually(t, "credit granted from PaymentConfirmed", 30*time.Second, func() bool {
		a := balance(t, buyer, campaignID)
		return a.status == 200 && num(a.body, "available") == float64(credits)
	})
	return purchase{orderID: orderID, packageID: str(pkg.body, "package_id")}
}

// kidOf reads the key id from a JWT header (no verification: this is only to see which key signed it).
func kidOf(t *testing.T, token string) string {
	t.Helper()
	parts := strings.Split(token, ".")
	raw, err := base64.RawURLEncoding.DecodeString(parts[0])
	if err != nil {
		t.Fatalf("token header: %v", err)
	}
	var h struct{ Kid string }
	if err := json.Unmarshal(raw, &h); err != nil || h.Kid == "" {
		t.Fatalf("token header %s: %v", raw, err)
	}
	return h.Kid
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
	}, admin)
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

	// Voting without a token is rejected.
	if r := call(t, "POST", votePath, map[string]any{"candidate_id": alpha, "vote_count": 1, "vote_type": "FREE"},
		map[string]string{"Idempotency-Key": "unauth-1"}); r.status != 401 {
		t.Fatalf("vote without token: %d %s", r.status, r.raw)
	}

	// 3. payment-service → credit-service: buy credit (the only way to get it), then a paid vote through the saga.
	buyCredit(t, admin, campaignID, payer, 1000)
	paid := vote(payer.token, "paid-1", beta, "PAID", 3)
	if paid.status != 201 || num(paid.body, "points") != 30 {
		t.Fatalf("paid vote: %d %s", paid.status, paid.raw)
	}
	eventually(t, "credit capture", 30*time.Second, func() bool {
		a := balance(t, payer, campaignID).body
		return num(a, "available") == 700 && num(a, "reserved") == 0
	})
	buyCredit(t, admin, campaignID, poor, 150)
	// A balance and its ledger are readable by their owner only.
	payerBalance := creditURL + "/v1/accounts/" + payer.id + "/campaigns/" + campaignID
	for _, path := range []string{payerBalance, payerBalance + "/ledger"} {
		if r := call(t, "GET", path, nil, nil); r.status != 401 {
			t.Fatalf("credit read without a token: %d %s", r.status, r.raw)
		}
		if r := call(t, "GET", path, nil, map[string]string{"Authorization": "Bearer " + poor.token}); r.status != 404 {
			t.Fatalf("credit read of another account: %d %s", r.status, r.raw)
		}
	}
	if r := vote(poor.token, "paid-x", alpha, "PAID", 2); str(r.body, "error", "code") != "INSUFFICIENT_CREDIT" {
		t.Fatalf("insufficient: %d %s", r.status, r.raw)
	}

	// A chargeback blocks further purchases in this campaign only; the credit it paid for stays.
	chargeback := newAccount(t)
	disputed := buyCredit(t, admin, campaignID, chargeback, 300)
	if r := call(t, "POST", paymentDirectURL+"/internal/v1/fake-provider/orders/"+disputed.orderID+"/dispute", nil, nil); r.status != 200 {
		t.Fatalf("dispute: %d %s", r.status, r.raw)
	}
	auth := map[string]string{"Authorization": "Bearer " + chargeback.token}
	again := call(t, "POST", paymentURL+"/v1/orders", map[string]any{"campaign_id": campaignID, "package_id": disputed.packageID}, auth)
	if again.status != 409 || str(again.body, "error", "code") != "PURCHASE_BLOCKED" {
		t.Fatalf("purchase with an open debt: %d %s", again.status, again.raw)
	}
	if a := balance(t, chargeback, campaignID); num(a.body, "available") != 300 {
		t.Fatalf("credit already granted must stay after a chargeback: %s", a.raw)
	}

	// An operator refunds the unspent credit of a paid purchase; credit-service decides the amount.
	refundee := newAccount(t)
	refunded := buyCredit(t, admin, campaignID, refundee, 200)
	if r := call(t, "POST", paymentDirectURL+"/internal/v1/orders/"+refunded.orderID+"/refund", nil, nil); r.status != 200 || num(r.body, "refunded_credits") != 200 || str(r.body, "state") != "REFUNDED" {
		t.Fatalf("refund: %d %s", r.status, r.raw)
	}
	if a := balance(t, refundee, campaignID); num(a.body, "available") != 0 {
		t.Fatalf("refunded credit must leave the balance: %s", a.raw)
	}

	// Signing keys rotate without a restart: voting-api learns the new key from the JWKS the first time it
	// sees its key id. (identity-service signs with the old key for up to 30 s after a rotation.)
	oldKid := kidOf(t, fan1.token)
	if r := call(t, "POST", identityDirectURL+"/internal/v1/keys/rotate", nil, nil); r.status != 200 {
		t.Fatalf("rotate: %d %s", r.status, r.raw)
	}
	var rotated string
	eventually(t, "identity-service signing with the rotated key", 60*time.Second, func() bool {
		// Asked of identity-service itself: polling through the gateway would run into its login rate limit.
		r := call(t, "POST", identityDirectURL+"/v1/auth/login", map[string]any{"email": fan1.email, "password": fan1.password}, nil)
		if r.status != 200 {
			return false
		}
		rotated = str(r.body, "access_token")
		return kidOf(t, rotated) != oldKid
	})
	if r := call(t, "GET", voteURL+"/v1/me/votes", nil, map[string]string{"Authorization": "Bearer " + rotated}); r.status != 200 {
		t.Fatalf("history with a token signed by the rotated key: %d %s", r.status, r.raw)
	}
	if r := call(t, "GET", voteURL+"/v1/me/votes", nil, map[string]string{"Authorization": "Bearer " + payer.token}); r.status != 200 {
		t.Fatalf("a token signed by the retired key stays valid during the overlap: %d %s", r.status, r.raw)
	}

	// 3b. Account security: password reset revokes prior refresh tokens, and Email OTP challenge gates sign-in.
	secUser := newAccount(t)
	if r := call(t, "POST", identityURL+"/v1/auth/password-reset/request", map[string]any{"email": secUser.email}, nil); r.status != 202 {
		t.Fatalf("password reset request: %d %s", r.status, r.raw)
	}
	resetCode := mailedCodeWithPrefix(t, secUser.email, "Votee password reset code:")
	vr := call(t, "POST", identityURL+"/v1/auth/password-reset/verify", map[string]any{"email": secUser.email, "code": resetCode}, nil)
	if vr.status != 200 || str(vr.body, "reset_token") == "" {
		t.Fatalf("password reset verify: %d %s", vr.status, vr.raw)
	}
	newPassword := "smoke-reset-password-" + uuid.NewString()[:8]
	if r := call(t, "POST", identityURL+"/v1/auth/password-reset/confirm",
		map[string]any{"reset_token": str(vr.body, "reset_token"), "new_password": newPassword}, nil); r.status != 204 {
		t.Fatalf("password reset confirm: %d %s", r.status, r.raw)
	}
	if r := call(t, "POST", identityURL+"/v1/auth/login", map[string]any{"email": secUser.email, "password": secUser.password}, nil); r.status != 401 {
		t.Fatalf("old password should fail after reset: %d %s", r.status, r.raw)
	}
	secLogin := call(t, "POST", identityURL+"/v1/auth/login", map[string]any{"email": secUser.email, "password": newPassword}, nil)
	if secLogin.status != 200 {
		t.Fatalf("login with reset password: %d %s", secLogin.status, secLogin.raw)
	}
	if r := call(t, "PUT", identityURL+"/v1/accounts/me/email-otp", map[string]any{"enabled": true},
		map[string]string{"Authorization": "Bearer " + str(secLogin.body, "access_token")}); r.status != 200 {
		t.Fatalf("enable email otp: %d %s", r.status, r.raw)
	}
	ch := call(t, "POST", identityURL+"/v1/auth/login", map[string]any{"email": secUser.email, "password": newPassword}, nil)
	if ch.status != 428 || str(ch.body, "error", "code") != "EMAIL_OTP_REQUIRED" {
		t.Fatalf("login with email otp enabled: %d %s", ch.status, ch.raw)
	}
	challengeToken := str(ch.body, "challenge", "challenge_token")
	if r := call(t, "POST", identityURL+"/v1/auth/email-otp/request", map[string]any{"challenge_token": challengeToken}, nil); r.status != 202 {
		t.Fatalf("request login email otp: %d %s", r.status, r.raw)
	}
	otpCode := mailedCodeWithPrefix(t, secUser.email, "Votee sign-in code:")
	if r := call(t, "POST", identityURL+"/v1/auth/email-otp/verify",
		map[string]any{"challenge_token": challengeToken, "code": otpCode}, nil); r.status != 200 || str(r.body, "access_token") == "" {
		t.Fatalf("verify login email otp: %d %s", r.status, r.raw)
	}

	// 4. Live ranking: Beta 3 + 30 = 33, Alpha 2.
	eventually(t, "live ranking", 30*time.Second, func() bool {
		r := call(t, "GET", voteURL+"/v1/campaigns/"+campaignID+"/ranking", nil, nil)
		s, _ := r.body["standings"].([]any)
		return len(s) == 2 && num(s[0].(map[string]any), "points") == 33 && num(s[1].(map[string]any), "points") == 2
	})

	// 4b. What a frontend reads: names in the ranking, the quota of the caller, the public campaign pages (no token).
	ranking := call(t, "GET", voteURL+"/v1/campaigns/"+campaignID+"/ranking", nil, nil)
	top := ranking.body["standings"].([]any)[0].(map[string]any)
	if str(ranking.body, "campaign_name") != str(created.body, "name") || str(top, "name") != "Beta" {
		t.Fatalf("ranking names: %s", ranking.raw)
	}
	quota := call(t, "GET", voteURL+"/v1/campaigns/"+campaignID+"/me/quota", nil, map[string]string{"Authorization": "Bearer " + payer.token})
	free, _ := quota.body["free"].(map[string]any)
	paidQuota, _ := quota.body["paid"].(map[string]any)
	if quota.status != 200 || num(free, "limit") != 5 || num(free, "used")+num(free, "remaining") != 5 ||
		num(paidQuota, "price") != 100 || num(paidQuota, "limit") != 10 || quota.body["identity_allowed"] != true || quota.body["accepting_votes"] != true {
		t.Fatalf("quota of the payer: %d %s", quota.status, quota.raw)
	}
	if r := call(t, "GET", voteURL+"/v1/campaigns/"+campaignID+"/me/quota", nil, nil); r.status != 401 {
		t.Fatalf("quota without a token: %d", r.status)
	}
	pub := call(t, "GET", campaignURL+"/v1/public/campaigns/"+campaignID, nil, nil)
	if pub.status != 200 || str(pub.body, "name") != str(created.body, "name") || len(pub.body["candidates"].([]any)) != 2 {
		t.Fatalf("public campaign: %d %s", pub.status, pub.raw)
	}
	if _, leaked := pub.body["snapshot_version"]; leaked {
		t.Fatalf("the public page leaks administrator fields: %s", pub.raw)
	}
	var listed bool
	list := call(t, "GET", campaignURL+"/v1/public/campaigns?status=ACTIVE&limit=200", nil, nil)
	for _, c := range list.body["campaigns"].([]any) {
		listed = listed || str(c.(map[string]any), "campaign_id") == campaignID
	}
	if list.status != 200 || !listed {
		t.Fatalf("public listing: %d (campaign listed: %v)", list.status, listed)
	}

	// 5. End early → closing barrier → FINALIZING → final tally → FINALIZED.
	// campaign-service activates a SCHEDULED campaign on its scheduler tick; END is only valid once ACTIVE.
	eventually(t, "campaign active", 10*time.Second, func() bool {
		return str(call(t, "GET", campaignURL+"/v1/campaigns/"+campaignID, nil, admin).body, "status") == "ACTIVE"
	})
	if r := call(t, "POST", campaignURL+"/v1/campaigns/"+campaignID+"/end", map[string]any{"reason": "smoke test"}, admin); r.status != 200 {
		t.Fatalf("end: %d %s", r.status, r.raw)
	}
	// A manual END reaches Voting Core asynchronously: probes may still be accepted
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
	if final.status != 200 || str(final.body, "checksum") != checksum || num(final.body, "tally_version") != 1 ||
		final.body["official"] != true {
		t.Fatalf("final ranking %d %s (campaign-service checksum %s)", final.status, final.raw, checksum)
	}

	// Integrity review: the votes' signals reach the integrity schema and the detectors run on them.
	eventually(t, "integrity scan", 30*time.Second, func() bool {
		r := call(t, "POST", internalURL+"/internal/v1/integrity/campaigns/"+campaignID+"/scan", nil, nil)
		return r.status == 200
	})
	if r := call(t, "GET", internalURL+"/internal/v1/integrity/campaigns/"+campaignID+"/cases", nil, nil); r.status != 200 {
		t.Fatalf("review queue: %d %s", r.status, r.raw)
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
