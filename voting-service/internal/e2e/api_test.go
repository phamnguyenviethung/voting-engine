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

// TestAccessPolicyOverHTTP covers ADR-0010: a campaign with paid votes admits no guests, the policy
// is checked before quota, and a 403 is not stored as the outcome of an idempotency key.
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

	// free campaign: guests may vote
	openCampaign, openCandidate := seed(`{` + free + `}`)
	if r := vote(openCampaign, openCandidate, issuer.Guest("g_"+uuid.NewString()[:8]), "k"); r.status != http.StatusCreated {
		t.Fatalf("guest in a free campaign: %d %v", r.status, r.body)
	}

	// paid campaign without an explicit policy: ACCOUNT is the default, so guests are blocked
	paid, paidCandidate := seed(`{` + free + `,"paid_vote_price":10,"paid_vote_points":5}`)
	guest := issuer.Guest("g_" + uuid.NewString()[:8])
	if r := vote(paid, paidCandidate, guest, "k"); r.status != http.StatusForbidden || errCode(r) != "ACCOUNT_REQUIRED" {
		t.Fatalf("guest in a paid campaign: %d %v", r.status, r.body)
	}
	account := "acc-" + uuid.NewString()[:8]
	if r := vote(paid, paidCandidate, issuer.Account(account), "k"); r.status != http.StatusCreated {
		t.Fatalf("account in a paid campaign: %d %v", r.status, r.body)
	}
	// the refusal consumed nothing: no vote, no quota, no idempotency record for the guest
	var n int
	if err := pool.QueryRow(context.Background(), `SELECT count(*) FROM voting.idempotency_record WHERE campaign_id = $1`, paid).Scan(&n); err != nil {
		t.Fatal(err)
	}
	if n != 1 {
		t.Fatalf("idempotency records = %d, want 1 (only the account's vote)", n)
	}

	// a guest-friendly policy cannot be combined with paid votes (the snapshot is refused)
	bad := fmt.Sprintf(`{"status":"ACTIVE","starts_at":%q,"ends_at":%q,"timezone":"UTC","snapshot_version":1,"rule_set_version":1,
		"rules":{`+free+`,"paid_vote_price":10,"paid_vote_points":5,"min_identity":"GUEST"},"candidates":[]}`,
		now.Add(-time.Hour).Format(time.RFC3339), now.Add(time.Hour).Format(time.RFC3339))
	if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+uuid.NewString(), bad, nil); r.status != http.StatusBadRequest {
		t.Fatalf("paid campaign admitting guests: %d %v", r.status, r.body)
	}

	// VERIFIED_ACCOUNT campaigns: a plain account is told to verify
	strict, strictCandidate := seed(`{` + free + `,"min_identity":"VERIFIED_ACCOUNT"}`)
	if r := vote(strict, strictCandidate, issuer.Account(account), "k"); r.status != http.StatusForbidden || errCode(r) != "VERIFICATION_REQUIRED" {
		t.Fatalf("account in a verified campaign: %d %v", r.status, r.body)
	}
	if r := vote(strict, strictCandidate, issuer.Verified(account), "k"); r.status != http.StatusCreated {
		t.Fatalf("verified account: %d %v", r.status, r.body)
	}
}
