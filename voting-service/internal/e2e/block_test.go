package e2e

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/httpapi"
	"github.com/votee/voting-service/internal/integrity"
	"github.com/votee/voting-service/internal/integrity/integritystore"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

// TestConfirmedAccountCannotVoteAgainOverHTTP: once a reviewer confirms a case while the campaign is still open, its
// accounts cannot replace the invalidated votes.
func TestConfirmedAccountCannotVoteAgainOverHTTP(t *testing.T) {
	ctx := context.Background()
	store := pgstore.New(pool)
	reviewer := integrity.NewReviewer(integritystore.New(pool), store, integrity.DefaultThresholds())
	srv := httptest.NewServer(httpapi.NewRouter(httpapi.Deps{Auth: issuer.Verifier(), Votes: app.New(store, store),
		Ready: store, Quota: store, Integrity: reviewer}))
	defer srv.Close()
	internal := httptest.NewServer(httpapi.NewInternalRouter(httpapi.InternalDeps{Snapshots: store, Token: internalToken}))
	defer internal.Close()
	c := client{t: t, base: srv.URL}
	ic := client{t: t, base: internal.URL, token: internalToken}

	campaign, alpha := uuid.New(), uuid.New()
	snapshot := fmt.Sprintf(`{"status":"ACTIVE","starts_at":%q,"ends_at":%q,"timezone":"UTC","snapshot_version":1,"rule_set_version":1,
		"rules":{"free_votes_per_period":5,"quota_period":"DAY","max_votes_per_request":1,"free_vote_points":1},
		"candidates":[{"candidate_id":%q,"status":"ACTIVE"}]}`,
		time.Now().Add(-time.Hour).UTC().Format(time.RFC3339Nano), time.Now().Add(time.Hour).UTC().Format(time.RFC3339Nano), alpha)
	if r := ic.do(http.MethodPut, "/internal/v1/campaign-snapshots/"+campaign.String(), snapshot, nil); r.status != 200 {
		t.Fatalf("seed: %d %v", r.status, r.body)
	}

	cheat := "cheat-" + uuid.NewString()
	vote := func() response {
		return c.do(http.MethodPost, "/v1/campaigns/"+campaign.String()+"/votes", fmt.Sprintf(`{"candidate_id":%q}`, alpha),
			map[string]string{"Authorization": bearer(issuer.Account(cheat)), "Idempotency-Key": uuid.NewString()})
	}
	if r := vote(); r.status != http.StatusCreated {
		t.Fatalf("first vote: %d %v", r.status, r.body)
	}

	var caseID uuid.UUID
	if err := pool.QueryRow(ctx, `
		WITH c AS (
		    INSERT INTO integrity.review_case (case_id, campaign_id, rule, subject_key, score, evidence, status, created_at, updated_at)
		    VALUES (gen_random_uuid(), $1, 'REGULAR_INTERVAL', $2, 90, '{}', 'OPEN', now(), now()) RETURNING case_id
		)
		INSERT INTO integrity.review_case_member (case_id, actor_id) SELECT case_id, $2 FROM c RETURNING case_id`,
		campaign, cheat).Scan(&caseID); err != nil {
		t.Fatal(err)
	}
	decided := c.do(http.MethodPost, "/v1/integrity/cases/"+caseID.String()+"/decision", `{"decision":"CONFIRM","reason":"scripted"}`,
		map[string]string{"Authorization": bearer(issuer.WithRoles("op-7", "ADMIN"))})
	if decided.status != 200 || decided.body["invalidated_votes"] != float64(1) {
		t.Fatalf("confirm: %d %v", decided.status, decided.body)
	}

	if r := vote(); r.status != http.StatusConflict || errCode(r) != "ACTOR_BLOCKED" {
		t.Fatalf("confirmed account: %d %v", r.status, r.body)
	}
	if r := c.do(http.MethodGet, "/v1/campaigns/"+campaign.String()+"/me/quota", "",
		map[string]string{"Authorization": bearer(issuer.Account(cheat))}); r.status != 200 || r.body["blocked"] != true {
		t.Fatalf("confirmed account quota: %d %v", r.status, r.body)
	}
}
