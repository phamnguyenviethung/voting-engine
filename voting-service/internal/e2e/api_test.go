// Package e2e exercises voting-api over HTTP against a real, migrated PostgreSQL database.
package e2e

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/votee/voting-service/internal/auth/authtest"
	"github.com/votee/voting-service/internal/httpapi"
	"github.com/votee/voting-service/internal/platform/postgres"
	"github.com/votee/voting-service/internal/platform/testdb"
	"github.com/votee/voting-service/internal/ranking"
	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

var pool *pgxpool.Pool

const internalToken = "e2e-internal-token"

func TestMain(m *testing.M) {
	flag.Parse()
	if testing.Short() {
		fmt.Println("skipping end-to-end tests in -short mode")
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
	pool, err = postgres.NewPool(ctx, db.URL, "e2e-test", 10)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	defer pool.Close()
	return m.Run()
}

type client struct {
	t     *testing.T
	base  string
	token string // internal token, sent on every request when set
}

type response struct {
	status int
	header http.Header
	body   map[string]any
}

func (c client) do(method, path, body string, headers map[string]string) response {
	c.t.Helper()
	req, err := http.NewRequest(method, c.base+path, strings.NewReader(body))
	if err != nil {
		c.t.Fatal(err)
	}
	if c.token != "" {
		req.Header.Set(httpapi.InternalTokenHeader, c.token)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		c.t.Fatal(err)
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(res.Body)
	out := response{status: res.StatusCode, header: res.Header}
	if err := json.Unmarshal(raw, &out.body); err != nil {
		c.t.Fatalf("%s %s: decode %q: %v", method, path, raw, err)
	}
	return out
}

func errCode(r response) string {
	e, _ := r.body["error"].(map[string]any)
	code, _ := e["code"].(string)
	return code
}

var issuer = authtest.NewIssuer("e2e-key")

func bearer(token string) string { return "Bearer " + token }

func TestVoteFlowOverHTTP(t *testing.T) {
	store := pgstore.New(pool)
	srv := httptest.NewServer(httpapi.NewRouter(httpapi.Deps{Auth: issuer.Verifier(), Votes: app.New(store, store), Ready: store}))
	defer srv.Close()
	internal := httptest.NewServer(httpapi.NewInternalRouter(httpapi.InternalDeps{Snapshots: store, Token: internalToken}))
	defer internal.Close()
	c := client{t: t, base: srv.URL}
	ic := client{t: t, base: internal.URL, token: internalToken}

	if r := c.do(http.MethodGet, "/readyz", "", nil); r.status != http.StatusOK {
		t.Fatalf("readyz = %d", r.status)
	}

	campaignID, candidateID := uuid.New(), uuid.New()
	now := time.Now().UTC()
	snapshot := fmt.Sprintf(`{
		"status": "ACTIVE",
		"starts_at": %q, "ends_at": %q,
		"timezone": "Asia/Ho_Chi_Minh",
		"snapshot_version": 1, "rule_set_version": 1,
		"rules": {"free_votes_per_period": 3, "quota_period": "DAY", "max_votes_per_request": 2, "free_vote_points": 1},
		"candidates": [{"candidate_id": %q, "status": "ACTIVE"}]
	}`, now.Add(-time.Hour).Format(time.RFC3339), now.Add(time.Hour).Format(time.RFC3339), candidateID)
	if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+campaignID.String(), snapshot, nil); r.status != 200 || r.body["applied"] != true {
		t.Fatalf("apply snapshot: %d %v", r.status, r.body)
	}

	actor := "e2e-" + uuid.NewString()
	token := bearer(issuer.Account(actor))
	votePath := "/v1/campaigns/" + campaignID.String() + "/votes"
	vote := func(key string, count int) response {
		return c.do(http.MethodPost, votePath, fmt.Sprintf(`{"candidate_id":%q,"vote_count":%d}`, candidateID, count),
			map[string]string{"Authorization": token, "Idempotency-Key": key})
	}

	first := vote("k1", 2)
	if first.status != http.StatusCreated || first.body["status"] != "ACCEPTED" {
		t.Fatalf("first vote: %d %v", first.status, first.body)
	}
	if first.header.Get("Idempotent-Replayed") != "" {
		t.Fatal("first vote marked as replayed")
	}

	retry := vote("k1", 2)
	if retry.status != http.StatusCreated || retry.header.Get("Idempotent-Replayed") != "true" {
		t.Fatalf("retry: %d %v %v", retry.status, retry.header, retry.body)
	}
	if fmt.Sprint(retry.body) != fmt.Sprint(first.body) {
		t.Fatalf("replayed body differs:\n%v\n%v", first.body, retry.body)
	}

	if r := vote("k1", 1); r.status != http.StatusUnprocessableEntity || errCode(r) != "IDEMPOTENCY_KEY_REUSED" {
		t.Fatalf("key reuse: %d %v", r.status, r.body)
	}
	if r := vote("k2", 2); r.status != http.StatusConflict || errCode(r) != "QUOTA_EXCEEDED" {
		t.Fatalf("over quota: %d %v", r.status, r.body)
	}
	if r := vote("k2", 2); r.header.Get("Idempotent-Replayed") != "true" || errCode(r) != "QUOTA_EXCEEDED" {
		t.Fatalf("replayed rejection: %d %v", r.status, r.body)
	}
	if r := vote("k3", 1); r.status != http.StatusCreated {
		t.Fatalf("last free vote: %d %v", r.status, r.body)
	}

	hist := c.do(http.MethodGet, "/v1/me/votes?campaign_id="+campaignID.String(), "", map[string]string{"Authorization": token})
	votes, _ := hist.body["votes"].([]any)
	if hist.status != http.StatusOK || len(votes) != 2 || hist.body["next_cursor"] != nil {
		t.Fatalf("history: %d %v", hist.status, hist.body)
	}
}

// TestAccessPolicyOverHTTP covers account access enforcement, the default ACCOUNT policy,
// rejecting legacy GUEST tokens or snapshots, and checking policy before quota/idempotency.
func TestAccessPolicyOverHTTP(t *testing.T) {
	store := pgstore.New(pool)
	srv := httptest.NewServer(httpapi.NewRouter(httpapi.Deps{Auth: issuer.Verifier(), Votes: app.New(store, store), Ready: store}))
	defer srv.Close()
	internal := httptest.NewServer(httpapi.NewInternalRouter(httpapi.InternalDeps{Snapshots: store, Token: internalToken}))
	defer internal.Close()
	c := client{t: t, base: srv.URL}
	ic := client{t: t, base: internal.URL, token: internalToken}

	now := time.Now().UTC()
	seed := func(rules string) (campaign, candidate uuid.UUID) {
		campaign, candidate = uuid.New(), uuid.New()
		snapshot := fmt.Sprintf(`{"status":"ACTIVE","starts_at":%q,"ends_at":%q,"timezone":"Asia/Ho_Chi_Minh",
			"snapshot_version":1,"rule_set_version":1,"rules":%s,
			"candidates":[{"candidate_id":%q,"status":"ACTIVE"}]}`,
			now.Add(-time.Hour).Format(time.RFC3339), now.Add(time.Hour).Format(time.RFC3339), rules, candidate)
		if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+campaign.String(), snapshot, nil); r.status != 200 {
			t.Fatalf("seed: %d %v", r.status, r.body)
		}
		return campaign, candidate
	}
	vote := func(campaign, candidate uuid.UUID, token, key string) response {
		return c.do(http.MethodPost, "/v1/campaigns/"+campaign.String()+"/votes",
			fmt.Sprintf(`{"candidate_id":%q}`, candidate),
			map[string]string{"Authorization": bearer(token), "Idempotency-Key": key})
	}
	free := `"free_votes_per_period":3,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1`

	// free campaign without an explicit policy defaults to ACCOUNT: legacy GUEST tokens are refused with 401
	openCampaign, openCandidate := seed(`{` + free + `}`)
	legacyGuest := issuer.Mint("g_"+uuid.NewString()[:8], "GUEST", "GUEST", 0)
	if r := vote(openCampaign, openCandidate, legacyGuest, "k"); r.status != http.StatusUnauthorized {
		t.Fatalf("legacy guest in a free campaign: %d %v", r.status, r.body)
	}
	if r := vote(openCampaign, openCandidate, issuer.Account("acc-"+uuid.NewString()[:8]), "k"); r.status != http.StatusCreated {
		t.Fatalf("account in a free campaign: %d %v", r.status, r.body)
	}

	// paid campaign without an explicit policy also defaults to ACCOUNT
	paid, paidCandidate := seed(`{` + free + `,"paid_vote_price":10,"paid_vote_points":5}`)
	if r := vote(paid, paidCandidate, legacyGuest, "k"); r.status != http.StatusUnauthorized {
		t.Fatalf("legacy guest in a paid campaign: %d %v", r.status, r.body)
	}
	account := "acc-" + uuid.NewString()[:8]
	if r := vote(paid, paidCandidate, issuer.Account(account), "k"); r.status != http.StatusCreated {
		t.Fatalf("account in a paid campaign: %d %v", r.status, r.body)
	}
	// the refusal consumed nothing: only the account's vote left an idempotency record
	var n int
	if err := pool.QueryRow(context.Background(), `SELECT count(*) FROM voting.idempotency_record WHERE campaign_id = $1`, paid).Scan(&n); err != nil {
		t.Fatal(err)
	}
	if n != 1 {
		t.Fatalf("idempotency records = %d, want 1 (only the account's vote)", n)
	}

	// a GUEST policy is refused in snapshots (both free and paid)
	for _, extra := range []string{"", `,"paid_vote_price":10,"paid_vote_points":5`} {
		bad := fmt.Sprintf(`{"status":"ACTIVE","starts_at":%q,"ends_at":%q,"timezone":"UTC","snapshot_version":1,"rule_set_version":1,
			"rules":{`+free+extra+`,"min_identity":"GUEST"},"candidates":[]}`,
			now.Add(-time.Hour).Format(time.RFC3339), now.Add(time.Hour).Format(time.RFC3339))
		if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+uuid.NewString(), bad, nil); r.status != http.StatusBadRequest {
			t.Fatalf("campaign admitting guests: %d %v", r.status, r.body)
		}
	}

	// VERIFIED_ACCOUNT campaigns: a plain account is told to verify, storing no idempotency record
	strict, strictCandidate := seed(`{` + free + `,"min_identity":"VERIFIED_ACCOUNT"}`)
	if r := vote(strict, strictCandidate, issuer.Account(account), "k"); r.status != http.StatusForbidden || errCode(r) != "VERIFICATION_REQUIRED" {
		t.Fatalf("account in a verified campaign: %d %v", r.status, r.body)
	}
	if r := vote(strict, strictCandidate, issuer.Verified(account), "k"); r.status != http.StatusCreated {
		t.Fatalf("verified account: %d %v", r.status, r.body)
	}
}

// TestAccountAgeFreezeAndAuditOverHTTP covers the account age, ranking freeze and audit rules: a minimum account age, a ranking that freezes before
// the end (with its closing barrier), and the read-only audit endpoints.
func TestAccountAgeFreezeAndAuditOverHTTP(t *testing.T) {
	store := pgstore.New(pool)
	srv := httptest.NewServer(httpapi.NewRouter(httpapi.Deps{Auth: issuer.Verifier(), Votes: app.New(store, store), Ready: store,
		Ranking: ranking.NewReader(ranking.NewProjector(pool), nil), Quota: store, Final: store, Frozen: store, Audit: store,
		Corrections: store}))
	defer srv.Close()
	internal := httptest.NewServer(httpapi.NewInternalRouter(httpapi.InternalDeps{Snapshots: store, Token: internalToken}))
	defer internal.Close()
	c := client{t: t, base: srv.URL}
	ic := client{t: t, base: internal.URL, token: internalToken}

	put := func(campaign, a, b uuid.UUID, version int, status string, endsAt time.Time, rules string) {
		t.Helper()
		snapshot := fmt.Sprintf(`{"status":%q,"starts_at":%q,"ends_at":%q,"timezone":"UTC","snapshot_version":%d,"rule_set_version":1,
			"rules":%s,"candidates":[{"candidate_id":%q,"status":"ACTIVE"},{"candidate_id":%q,"status":"ACTIVE"}]}`,
			status, time.Now().Add(-time.Hour).UTC().Format(time.RFC3339Nano), endsAt.UTC().Format(time.RFC3339Nano), version, rules, a, b)
		if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+campaign.String(), snapshot, nil); r.status != 200 {
			t.Fatalf("seed: %d %v", r.status, r.body)
		}
	}
	vote := func(campaign, candidate uuid.UUID, token string) response {
		return c.do(http.MethodPost, "/v1/campaigns/"+campaign.String()+"/votes", fmt.Sprintf(`{"candidate_id":%q}`, candidate),
			map[string]string{"Authorization": bearer(token), "Idempotency-Key": uuid.NewString()})
	}
	free := `"free_votes_per_period":10,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1`

	t.Run("minimum account age", func(t *testing.T) {
		campaign, a, b := uuid.New(), uuid.New(), uuid.New()
		put(campaign, a, b, 1, "ACTIVE", time.Now().Add(time.Hour), `{`+free+`,"min_identity":"ACCOUNT","min_account_age_seconds":3600}`)
		young := vote(campaign, a, issuer.AccountCreated("young-"+uuid.NewString()[:8], time.Now().Add(-10*time.Minute)))
		if young.status != http.StatusForbidden || errCode(young) != "ACCOUNT_TOO_NEW" {
			t.Fatalf("young account: %d %v", young.status, young.body)
		}
		if r := vote(campaign, a, issuer.Account("noclaim-"+uuid.NewString()[:8])); errCode(r) != "ACCOUNT_TOO_NEW" {
			t.Fatalf("token without acct_created_at: %d %v", r.status, r.body)
		}
		if r := vote(campaign, a, issuer.AccountCreated("old-"+uuid.NewString()[:8], time.Now().Add(-2*time.Hour))); r.status != http.StatusCreated {
			t.Fatalf("old account: %d %v", r.status, r.body)
		}
		bad := uuid.New()
		snapshot := fmt.Sprintf(`{"status":"ACTIVE","starts_at":%q,"ends_at":%q,"timezone":"UTC","snapshot_version":1,"rule_set_version":1,
			"rules":{`+free+`,"min_identity":"GUEST","min_account_age_seconds":60},"candidates":[]}`,
			time.Now().Add(-time.Hour).UTC().Format(time.RFC3339), time.Now().Add(time.Hour).UTC().Format(time.RFC3339))
		if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+bad.String(), snapshot, nil); r.status != http.StatusBadRequest {
			t.Fatalf("min_identity GUEST must be refused: %d %v", r.status, r.body)
		}
	})

	t.Run("step-up email OTP", func(t *testing.T) {
		campaign, a, b := uuid.New(), uuid.New(), uuid.New()
		put(campaign, a, b, 1, "ACTIVE", time.Now().Add(time.Hour), `{`+free+`,"otp_max_age_seconds":300}`)

		noOtp := issuer.Account("no-otp-" + uuid.NewString()[:8])
		if q := c.do(http.MethodGet, "/v1/campaigns/"+campaign.String()+"/me/quota", "", map[string]string{"Authorization": bearer(noOtp)}); q.status != http.StatusOK || q.body["identity_allowed"] != false {
			t.Fatalf("quota without otp_verified_at: %d %v", q.status, q.body)
		}
		idemKey := uuid.NewString()
		denied := c.do(http.MethodPost, "/v1/campaigns/"+campaign.String()+"/votes", fmt.Sprintf(`{"candidate_id":%q}`, a),
			map[string]string{"Authorization": bearer(noOtp), "Idempotency-Key": idemKey})
		if denied.status != http.StatusPreconditionRequired || errCode(denied) != "EMAIL_OTP_REQUIRED" {
			t.Fatalf("vote without step-up OTP: %d %v", denied.status, denied.body)
		}
		if ch, ok := denied.body["challenge"].(map[string]any); !ok || ch["channel"] != "EMAIL" || ch["action"] != "STEP_UP" {
			t.Fatalf("unexpected challenge payload: %v", denied.body)
		}

		stale := issuer.OtpVerified("stale-otp-"+uuid.NewString()[:8], time.Now().Add(-10*time.Minute))
		if r := vote(campaign, a, stale); r.status != http.StatusPreconditionRequired || errCode(r) != "EMAIL_OTP_REQUIRED" {
			t.Fatalf("stale step-up OTP: %d %v", r.status, r.body)
		}

		fresh := issuer.OtpVerified("fresh-otp-"+uuid.NewString()[:8], time.Now().Add(-30*time.Second))
		if q := c.do(http.MethodGet, "/v1/campaigns/"+campaign.String()+"/me/quota", "", map[string]string{"Authorization": bearer(fresh)}); q.status != http.StatusOK || q.body["identity_allowed"] != true {
			t.Fatalf("quota with fresh otp_verified_at: %d %v", q.status, q.body)
		}
		// Reusing the earlier failed actor's fresh token + same idempotency key succeeds because 428 was never stored.
		freshSameActor := issuer.OtpVerified("fresh-retry-"+uuid.NewString()[:8], time.Now().Add(-10*time.Second))
		if r := c.do(http.MethodPost, "/v1/campaigns/"+campaign.String()+"/votes", fmt.Sprintf(`{"candidate_id":%q}`, a),
			map[string]string{"Authorization": bearer(freshSameActor), "Idempotency-Key": idemKey}); r.status != http.StatusCreated {
			t.Fatalf("fresh step-up OTP vote: %d %v", r.status, r.body)
		}
	})

	t.Run("ranking freeze", func(t *testing.T) {
		campaign, a, b := uuid.New(), uuid.New(), uuid.New()
		endsAt := time.Now().Add(time.Hour)
		put(campaign, a, b, 1, "ACTIVE", endsAt, `{`+free+`}`)
		for range 2 {
			if r := vote(campaign, a, issuer.Account("fan-"+uuid.NewString()[:8])); r.status != http.StatusCreated {
				t.Fatalf("vote before the freeze: %d %v", r.status, r.body)
			}
		}
		// Freeze from now on: the freeze instant is ends_at - ranking_freeze_seconds.
		freeze := int(endsAt.Sub(time.Now().Add(300 * time.Millisecond)).Seconds()) // whole seconds: rounds the instant up
		frozenAt := endsAt.Add(-time.Duration(freeze) * time.Second)
		frozenRules := fmt.Sprintf(`{`+free+`,"ranking_freeze_seconds":%d}`, freeze)
		put(campaign, a, b, 2, "ACTIVE", endsAt, frozenRules)
		time.Sleep(time.Until(frozenAt) + time.Second)
		if r := vote(campaign, b, issuer.Account("late-"+uuid.NewString()[:8])); r.status != http.StatusCreated {
			t.Fatalf("votes are still accepted during the freeze: %d %v", r.status, r.body)
		}

		path := "/v1/campaigns/" + campaign.String() + "/ranking"
		if r := c.do(http.MethodGet, path, "", nil); r.status != http.StatusServiceUnavailable || errCode(r) != "RANKING_FREEZING" ||
			r.header.Get("Retry-After") == "" {
			t.Fatalf("inside the closing barrier: %d %v", r.status, r.body)
		}
		auditor := map[string]string{"Authorization": bearer(issuer.WithRoles("auditor-1", "AUDITOR"))}
		if r := c.do(http.MethodGet, path, "", auditor); r.status != http.StatusOK || r.body["kind"] != "LIVE" {
			t.Fatalf("an auditor sees the live ranking: %d %v", r.status, r.body)
		}

		time.Sleep(time.Until(frozenAt.Add(voting.FreezeBarrier)) + 200*time.Millisecond)
		frozen := c.do(http.MethodGet, path, "", nil)
		standings, _ := frozen.body["standings"].([]any)
		if frozen.status != http.StatusOK || frozen.body["kind"] != "FROZEN" || len(standings) != 1 {
			t.Fatalf("frozen ranking: %d %v", frozen.status, frozen.body)
		}
		top := standings[0].(map[string]any)
		if top["candidate_id"] != a.String() || top["points"] != float64(2) {
			t.Fatalf("the frozen ranking must hold only the votes before the freeze: %v", standings)
		}
		// Concurrent first reads compute it once; later reads return the stored one.
		var runs int
		if err := pool.QueryRow(context.Background(), `SELECT count(*) FROM voting.frozen_ranking_run WHERE campaign_id = $1`, campaign).Scan(&runs); err != nil || runs != 1 {
			t.Fatalf("runs = %d (%v)", runs, err)
		}

		put(campaign, a, b, 3, "FINALIZED", endsAt, frozenRules)
		if r := c.do(http.MethodGet, path, "", nil); r.body["kind"] != "FROZEN" {
			t.Fatalf("without a final tally the ranking stays frozen: %d %v", r.status, r.body)
		}
		if _, err := pool.Exec(context.Background(), `INSERT INTO voting.final_tally_run
			(campaign_id, tally_version, ledger_watermark, entry_count, checksum, reason, computed_at)
			VALUES ($1, 1, 0, 0, 'test', 'test', now())`, campaign); err != nil {
			t.Fatal(err)
		}
		if r := c.do(http.MethodGet, path, "", nil); r.body["kind"] != "LIVE" {
			t.Fatalf("once the official final tally exists the ranking is not frozen: %d %v", r.status, r.body)
		}
	})

	t.Run("audit endpoints", func(t *testing.T) {
		campaign, a, b := uuid.New(), uuid.New(), uuid.New()
		put(campaign, a, b, 1, "ACTIVE", time.Now().Add(time.Hour), `{`+free+`}`)
		voted := vote(campaign, a, issuer.Account("fraud-"+uuid.NewString()[:8]))
		voteID, _ := voted.body["vote_id"].(string)
		invalidate := func(role, body string) response {
			return c.do(http.MethodPost, "/v1/votes/"+voteID+"/invalidate", body,
				map[string]string{"Authorization": bearer(issuer.WithRoles("staff-7", role))})
		}
		if r := invalidate("AUDITOR", `{"reason":"review: bot cluster"}`); r.status != http.StatusForbidden || errCode(r) != "ADMIN_REQUIRED" {
			t.Fatalf("an auditor cannot invalidate: %d %v", r.status, r.body)
		}
		if r := invalidate("ADMIN", `{"reason":" "}`); r.status != http.StatusBadRequest {
			t.Fatalf("a reason is required: %d %v", r.status, r.body)
		}
		if r := invalidate("ADMIN", `{"reason":"review: bot cluster"}`); r.status != 200 {
			t.Fatalf("invalidate: %d %v", r.status, r.body)
		}
		base := "/v1/audit/campaigns/" + campaign.String()
		if r := c.do(http.MethodGet, base+"/invalidations", "", map[string]string{"Authorization": bearer(issuer.Account("someone"))}); r.status != http.StatusForbidden || errCode(r) != "AUDITOR_REQUIRED" {
			t.Fatalf("a plain account: %d %v", r.status, r.body)
		}
		for _, role := range []string{"AUDITOR", "ADMIN"} {
			h := map[string]string{"Authorization": bearer(issuer.WithRoles("staff", role))}
			r := c.do(http.MethodGet, base+"/invalidations", "", h)
			items, _ := r.body["invalidations"].([]any)
			if r.status != 200 || len(items) != 1 || items[0].(map[string]any)["reason"] != "review: bot cluster" ||
				items[0].(map[string]any)["invalidated_by"] != "staff-7" ||
				items[0].(map[string]any)["vote_id"] != voteID {
				t.Fatalf("%s invalidations: %d %v", role, r.status, r.body)
			}
			if r := c.do(http.MethodGet, base+"/tallies", "", h); r.status != 200 {
				t.Fatalf("%s tallies: %d %v", role, r.status, r.body)
			}
		}
	})
}
