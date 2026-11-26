package e2e

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/httpapi"
	"github.com/votee/voting-service/internal/integrity"
	"github.com/votee/voting-service/internal/integrity/integritystore"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

// TestIntegrityReviewAndCertificationOverHTTP follows the integrity review end to end: votes carry pseudonymous signals, a scan
// opens a case, a confirmation invalidates the case's votes and corrects the provisional final tally, and the public
// sees the result only once the campaign is CERTIFIED.
func TestIntegrityReviewAndCertificationOverHTTP(t *testing.T) {
	ctx := context.Background()
	store := pgstore.New(pool)
	reviewer := integrity.NewReviewer(integritystore.New(pool), store, integrity.DefaultThresholds())
	const ipHeader = "X-Test-Client-Ip"
	srv := httptest.NewServer(httpapi.NewRouter(httpapi.Deps{Auth: issuer.Verifier(), Votes: app.New(store, store), Ready: store,
		Final: store, Audit: store, Integrity: reviewer,
		Signals: &httpapi.SignalSource{Secret: []byte("e2e-signals"), ClientIPHeader: ipHeader}}))
	defer srv.Close()
	internal := httptest.NewServer(httpapi.NewInternalRouter(httpapi.InternalDeps{Snapshots: store, Corrections: store,
		Integrity: reviewer, Token: internalToken}))
	defer internal.Close()
	c := client{t: t, base: srv.URL}
	ic := client{t: t, base: internal.URL, token: internalToken}

	campaign, alpha, beta := uuid.New(), uuid.New(), uuid.New()
	put := func(version int, status string, endsAt time.Time) {
		t.Helper()
		snapshot := fmt.Sprintf(`{"status":%q,"starts_at":%q,"ends_at":%q,"timezone":"UTC","snapshot_version":%d,"rule_set_version":1,
			"rules":{"free_votes_per_period":5,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1,"review_period_seconds":3600},
			"candidates":[{"candidate_id":%q,"status":"ACTIVE"},{"candidate_id":%q,"status":"ACTIVE"}]}`,
			status, time.Now().Add(-time.Hour).UTC().Format(time.RFC3339Nano), endsAt.UTC().Format(time.RFC3339Nano), version, alpha, beta)
		if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+campaign.String(), snapshot, nil); r.status != 200 {
			t.Fatalf("seed %s: %d %v", status, r.status, r.body)
		}
	}
	put(1, "ACTIVE", time.Now().Add(time.Hour))

	vote := func(actor, ip string, candidate uuid.UUID) {
		t.Helper()
		r := c.do(http.MethodPost, "/v1/campaigns/"+campaign.String()+"/votes", fmt.Sprintf(`{"candidate_id":%q}`, candidate),
			map[string]string{"Authorization": bearer(issuer.AccountCreated(actor, time.Now().Add(-48*time.Hour))),
				"Idempotency-Key": uuid.NewString(), ipHeader: ip, "User-Agent": "python-requests/2.31"})
		if r.status != http.StatusCreated {
			t.Fatalf("vote %s: %d %v", actor, r.status, r.body)
		}
	}
	for i := range 12 { // a farm behind one /24
		vote(fmt.Sprintf("farm-%s-%d", campaign.String()[:8], i), fmt.Sprintf("198.51.100.%d", 10+i), alpha)
	}
	for i := range 3 { // ordinary fans, each on their own network
		vote(fmt.Sprintf("fan-%s-%d", campaign.String()[:8], i), fmt.Sprintf("203.0.%d.7", 110+i), beta)
	}

	// The signals travel in the vote's own transaction; here the outbox rows stand in for Kafka and integrity-ingest.
	rows, err := pool.Query(ctx, `SELECT payload FROM voting.outbox_event WHERE event_type = $1 AND partition_key = $2`,
		events.TypeVoteSignalsRecorded, campaign.String())
	if err != nil {
		t.Fatal(err)
	}
	var signals []events.VoteSignalsRecordedV1
	for rows.Next() {
		var raw []byte
		var s events.VoteSignalsRecordedV1
		if err := rows.Scan(&raw); err != nil {
			t.Fatal(err)
		}
		if strings.Contains(string(raw), "198.51.100") {
			t.Fatalf("signals must not carry the client address: %s", raw)
		}
		if err := json.Unmarshal(raw, &s); err != nil {
			t.Fatal(err)
		}
		signals = append(signals, s)
	}
	rows.Close()
	if len(signals) != 15 || signals[0].UserAgentFamily != "script" || signals[0].AccountCreatedAt == nil || signals[0].NetworkKey == "" {
		t.Fatalf("signals: %d %+v", len(signals), signals[0])
	}
	if err := integritystore.New(pool).RecordSignals(ctx, signals); err != nil {
		t.Fatal(err)
	}

	if r := ic.do(http.MethodPost, "/internal/v1/integrity/campaigns/"+campaign.String()+"/scan", "", nil); r.status != 200 {
		t.Fatalf("scan: %d %v", r.status, r.body)
	}
	listed := ic.do(http.MethodGet, "/internal/v1/integrity/campaigns/"+campaign.String()+"/cases?status=OPEN", "", nil)
	cases, _ := listed.body["cases"].([]any)
	if len(cases) != 1 {
		t.Fatalf("one network case expected: %v", listed.body)
	}
	farm := cases[0].(map[string]any)
	if farm["rule"] != string(integrity.RuleNetworkConcentration) || farm["member_count"] != float64(12) {
		t.Fatalf("case: %v", farm)
	}
	caseID := farm["case_id"].(string)
	auditor := map[string]string{"Authorization": bearer(issuer.WithRoles("auditor-2", "AUDITOR"))}
	if r := c.do(http.MethodGet, "/v1/audit/campaigns/"+campaign.String()+"/cases", "", auditor); r.status != 200 {
		t.Fatalf("auditor cases: %d %v", r.status, r.body)
	}

	// The campaign ends and gets its first, provisional, final tally.
	put(2, "ENDED", time.Now().Add(-20*time.Second))
	if _, _, err := store.ComputeFinalTally(ctx, events.FinalizationRequestedV1{CampaignID: campaign, SnapshotVersion: 2}, 10*time.Second); err != nil {
		t.Fatal(err)
	}
	put(3, "FINALIZED", time.Now().Add(-20*time.Second))
	final := "/v1/campaigns/" + campaign.String() + "/ranking?kind=final"
	if r := c.do(http.MethodGet, final, "", nil); r.status != http.StatusConflict || errCode(r) != "RESULT_UNDER_REVIEW" {
		t.Fatalf("public during review: %d %v", r.status, r.body)
	}
	if r := c.do(http.MethodGet, final, "", auditor); r.status != 200 || r.body["official"] != false || r.body["tally_version"] != float64(1) {
		t.Fatalf("auditor during review: %d %v", r.status, r.body)
	}

	// Confirming the case invalidates the farm's votes and corrects the tally once; deciding again is refused.
	decided := ic.do(http.MethodPost, "/internal/v1/integrity/cases/"+caseID+"/decision",
		`{"decision":"CONFIRM","reason":"12 accounts behind one /24 voting alpha only","decided_by":"op-7"}`, nil)
	if decided.status != 200 || decided.body["status"] != "CONFIRMED" || decided.body["invalidated_votes"] != float64(12) {
		t.Fatalf("confirm: %d %v", decided.status, decided.body)
	}
	again := ic.do(http.MethodPost, "/internal/v1/integrity/cases/"+caseID+"/decision",
		`{"decision":"DISMISS","reason":"second thoughts","decided_by":"op-8"}`, nil)
	if again.status != http.StatusConflict || errCode(again) != "CASE_ALREADY_DECIDED" {
		t.Fatalf("second decision: %d %v", again.status, again.body)
	}
	inv := c.do(http.MethodGet, "/v1/audit/campaigns/"+campaign.String()+"/invalidations", "", auditor)
	items, _ := inv.body["invalidations"].([]any)
	if len(items) != 12 || !strings.Contains(items[0].(map[string]any)["reason"].(string), caseID) {
		t.Fatalf("invalidations name the case: %v", inv.body)
	}

	// Certified: the corrected result is official and public.
	put(4, "CERTIFIED", time.Now().Add(-20*time.Second))
	official := c.do(http.MethodGet, final, "", nil)
	if official.status != 200 || official.body["official"] != true || official.body["tally_version"] != float64(2) {
		t.Fatalf("official result: %d %v", official.status, official.body)
	}
	standings, _ := official.body["standings"].([]any)
	top := standings[0].(map[string]any)
	if top["candidate_id"] != beta.String() || top["points"] != float64(3) {
		t.Fatalf("beta leads once the farm is removed: %v", standings)
	}
}
