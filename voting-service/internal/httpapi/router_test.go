package httpapi

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/auth/authtest"
	"github.com/votee/voting-service/internal/integrity"
	"github.com/votee/voting-service/internal/ranking"
	"github.com/votee/voting-service/internal/voting"
)

var testIssuer = authtest.NewIssuer("test-key")

// bearer is the Authorization header value of an ACCOUNT-level token for subject.
func bearer(subject string) string { return "Bearer " + testIssuer.Account(subject) }

type fakeVotes struct {
	gotCmd   voting.CastVoteCommand
	result   voting.CastResult
	err      error
	gotQuery voting.HistoryQuery
	page     voting.VotePage
}

func (f *fakeVotes) CastVote(_ context.Context, cmd voting.CastVoteCommand) (voting.CastResult, error) {
	f.gotCmd = cmd
	return f.result, f.err
}

func (f *fakeVotes) ListActorVotes(_ context.Context, q voting.HistoryQuery) (voting.VotePage, error) {
	f.gotQuery = q
	return f.page, f.err
}

func do(t *testing.T, h http.Handler, method, path, body string, headers map[string]string) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest(method, path, strings.NewReader(body))
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func errorCode(t *testing.T, rec *httptest.ResponseRecorder) string {
	t.Helper()
	var body errorBody
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("decode error body %q: %v", rec.Body.String(), err)
	}
	return body.Error.Code
}

func TestHealth(t *testing.T) {
	rec := do(t, NewRouter(Deps{}), http.MethodGet, "/healthz", "", nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200", rec.Code)
	}
}

func TestCastVoteMapsCommandAndAcceptedResponse(t *testing.T) {
	campaignID, candidateID := uuid.New(), uuid.New()
	vote := voting.Vote{VoteID: uuid.New(), CampaignID: campaignID, CandidateID: candidateID,
		VoteType: voting.VoteFree, VoteCount: 3, Points: 3, AcceptedAt: time.Now()}
	f := &fakeVotes{result: voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote, Replayed: true}}
	h := NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f})

	rec := do(t, h, http.MethodPost, "/v1/campaigns/"+campaignID.String()+"/votes",
		`{"candidate_id":"`+candidateID.String()+`","vote_count":3}`,
		map[string]string{"Authorization": bearer("actor-1"), HeaderIdempotencyKey: "k1"})

	if rec.Code != http.StatusCreated {
		t.Fatalf("status = %d, want 201: %s", rec.Code, rec.Body)
	}
	if rec.Header().Get(HeaderReplayed) != "true" {
		t.Fatal("replayed header missing")
	}
	want := voting.CastVoteCommand{ActorID: "actor-1", Identity: voting.IdentityAccount, CampaignID: campaignID, CandidateID: candidateID,
		VoteType: voting.VoteFree, VoteCount: 3, IdempotencyKey: "k1"}
	if f.gotCmd != want {
		t.Fatalf("command = %+v, want %+v", f.gotCmd, want)
	}
	var resp voteResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatal(err)
	}
	if resp.VoteID != vote.VoteID || resp.Status != "ACCEPTED" {
		t.Fatalf("unexpected response %+v", resp)
	}
}

func TestCastVoteTakesTheActorFromTheVerifiedToken(t *testing.T) {
	campaignID := uuid.New()
	path := "/v1/campaigns/" + campaignID.String() + "/votes"
	body := `{"candidate_id":"` + uuid.NewString() + `"}`
	vote := voting.Vote{VoteID: uuid.New()}
	accepted := voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote}
	idem := map[string]string{HeaderIdempotencyKey: "k"}
	with := func(token string) map[string]string {
		return map[string]string{"Authorization": "Bearer " + token, HeaderIdempotencyKey: "k"}
	}

	tests := []struct {
		name      string
		token     string
		wantActor string
		wantLevel voting.IdentityLevel
	}{
		{"account", testIssuer.Account("acc-1"), "acc-1", voting.IdentityAccount},
		{"verified", testIssuer.Verified("acc-2"), "acc-2", voting.IdentityVerifiedAccount},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			f := &fakeVotes{result: accepted}
			rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f}), http.MethodPost, path, body, with(tt.token))
			if rec.Code != http.StatusCreated {
				t.Fatalf("status = %d: %s", rec.Code, rec.Body)
			}
			if f.gotCmd.ActorID != tt.wantActor || f.gotCmd.Identity != tt.wantLevel {
				t.Fatalf("actor %q level %q, want %q %q", f.gotCmd.ActorID, f.gotCmd.Identity, tt.wantActor, tt.wantLevel)
			}
		})
	}

	// Legacy GUEST tokens are rejected as unauthenticated.
	recGuest := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: &fakeVotes{result: accepted}}), http.MethodPost, path, body,
		with(testIssuer.Mint("g_abc", "GUEST", "GUEST", 0)))
	if recGuest.Code != http.StatusUnauthorized {
		t.Fatalf("guest token accepted: %d", recGuest.Code)
	}

	// X-Actor-Id is no longer an identity: it is ignored, and without a token the request is refused.
	f := &fakeVotes{result: accepted}
	rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f}), http.MethodPost, path, body,
		map[string]string{"X-Actor-Id": "someone", HeaderIdempotencyKey: "k"})
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("header identity accepted: %d", rec.Code)
	}
	_ = idem
}

func TestCastVoteRejectsBadTokens(t *testing.T) {
	path := "/v1/campaigns/" + uuid.NewString() + "/votes"
	body := `{"candidate_id":"` + uuid.NewString() + `"}`
	other := authtest.NewIssuer("test-key") // same key id, different key: a forged signature
	valid := testIssuer.Account("a")
	parts := strings.Split(valid, ".")
	tests := map[string]string{
		"expired":       testIssuer.Mint("a", "ACCOUNT", "ACCOUNT", -time.Minute),
		"wrong key":     other.Account("a"),
		"tampered":      parts[0] + "." + parts[1] + "x." + parts[2],
		"no signature":  parts[0] + "." + parts[1] + ".",
		"unknown level": testIssuer.Mint("a", "ACCOUNT", "ROOT", 0),
		"no key id":     strings.Replace(valid, parts[0], "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9", 1),
	}
	for name, token := range tests {
		t.Run(name, func(t *testing.T) {
			f := &fakeVotes{}
			rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f}), http.MethodPost, path, body,
				map[string]string{"Authorization": "Bearer " + token, HeaderIdempotencyKey: "k"})
			if rec.Code != http.StatusUnauthorized || errorCode(t, rec) != "UNAUTHENTICATED" {
				t.Fatalf("got %d %s", rec.Code, rec.Body)
			}
			if f.gotCmd.ActorID != "" {
				t.Fatal("the vote service must not be called with an untrusted token")
			}
		})
	}
	// no verifier configured: everything is refused
	rec := do(t, NewRouter(Deps{Votes: &fakeVotes{}}), http.MethodPost, path, body,
		map[string]string{"Authorization": "Bearer " + valid, HeaderIdempotencyKey: "k"})
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("no verifier: %d", rec.Code)
	}
}

func TestCastVoteAccessDeniedIs403(t *testing.T) {
	path := "/v1/campaigns/" + uuid.NewString() + "/votes"
	body := `{"candidate_id":"` + uuid.NewString() + `"}`
	headers := map[string]string{"Authorization": "Bearer " + testIssuer.Account("acc-x"), HeaderIdempotencyKey: "k"}
	for required, code := range map[voting.IdentityLevel]string{
		voting.IdentityAccount: "ACCOUNT_REQUIRED", voting.IdentityVerifiedAccount: "VERIFICATION_REQUIRED"} {
		f := &fakeVotes{err: &voting.AccessDeniedError{Required: required}}
		rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f}), http.MethodPost, path, body, headers)
		if rec.Code != http.StatusForbidden || errorCode(t, rec) != code {
			t.Fatalf("%s: got %d %s", required, rec.Code, rec.Body)
		}
	}
}

func TestCastVoteDefaultsToOneFreeVote(t *testing.T) {
	vote := voting.Vote{VoteID: uuid.New()}
	f := &fakeVotes{result: voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote}}
	rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f}), http.MethodPost, "/v1/campaigns/"+uuid.NewString()+"/votes",
		`{"candidate_id":"`+uuid.NewString()+`"}`,
		map[string]string{"Authorization": bearer("a"), HeaderIdempotencyKey: "k"})
	if rec.Code != http.StatusCreated {
		t.Fatalf("status = %d", rec.Code)
	}
	if f.gotCmd.VoteCount != 1 || f.gotCmd.VoteType != voting.VoteFree {
		t.Fatalf("defaults not applied: %+v", f.gotCmd)
	}
	if rec.Header().Get(HeaderReplayed) != "" {
		t.Fatal("first execution must not be marked as replayed")
	}
}

func TestCastVoteRequestErrors(t *testing.T) {
	path := "/v1/campaigns/" + uuid.NewString() + "/votes"
	body := `{"candidate_id":"` + uuid.NewString() + `"}`
	full := map[string]string{"Authorization": bearer("a"), HeaderIdempotencyKey: "k"}
	tests := []struct {
		name    string
		path    string
		body    string
		headers map[string]string
		status  int
		code    string
	}{
		{"missing token", path, body, map[string]string{HeaderIdempotencyKey: "k"}, 401, "UNAUTHENTICATED"},
		{"not a bearer token", path, body, map[string]string{"Authorization": "Basic abc", HeaderIdempotencyKey: "k"}, 401, "UNAUTHENTICATED"},
		{"garbage token", path, body, map[string]string{"Authorization": "Bearer garbage", HeaderIdempotencyKey: "k"}, 401, "UNAUTHENTICATED"},
		{"missing idempotency key", path, body, map[string]string{"Authorization": bearer("a")}, 400, "INVALID_REQUEST"},
		{"bad campaign id", "/v1/campaigns/nope/votes", body, full, 400, "INVALID_REQUEST"},
		{"malformed json", path, `{`, full, 400, "INVALID_REQUEST"},
		{"unknown field", path, `{"candidate_id":"` + uuid.NewString() + `","x":1}`, full, 400, "INVALID_REQUEST"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: &fakeVotes{}}), http.MethodPost, tt.path, tt.body, tt.headers)
			if rec.Code != tt.status || errorCode(t, rec) != tt.code {
				t.Fatalf("got %d %s, want %d %s", rec.Code, rec.Body, tt.status, tt.code)
			}
		})
	}
}

func TestCastVoteOutcomeMapping(t *testing.T) {
	tests := []struct {
		name   string
		result voting.CastResult
		err    error
		status int
		code   string
	}{
		{"rejection", voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: voting.RejectQuotaExceeded}, nil, 409, "QUOTA_EXCEEDED"},
		{"validation", voting.CastResult{}, &voting.ValidationError{Reason: "bad"}, 400, "INVALID_REQUEST"},
		{"campaign not found", voting.CastResult{}, voting.ErrCampaignNotFound, 404, "CAMPAIGN_NOT_FOUND"},
		{"candidate not found", voting.CastResult{}, voting.ErrCandidateNotFound, 404, "CANDIDATE_NOT_FOUND"},
		{"key reused", voting.CastResult{}, voting.ErrIdempotencyKeyReused, 422, "IDEMPOTENCY_KEY_REUSED"},
		{"infrastructure", voting.CastResult{}, errors.New("connection reset"), 503, "TEMPORARILY_UNAVAILABLE"},
		{"credit unavailable", voting.CastResult{}, fmt.Errorf("reserve credit: %w", voting.ErrCreditUnavailable), 503, "CREDIT_UNAVAILABLE"},
		{"access denied after reservation", voting.CastResult{Outcome: voting.OutcomeRejected, Rejection: voting.RejectAccessDenied}, nil, 409, "ACCESS_DENIED"},
		{"step-up email OTP required", voting.CastResult{}, &voting.OtpRequiredError{MaxAgeSeconds: 300}, 428, "EMAIL_OTP_REQUIRED"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			f := &fakeVotes{result: tt.result, err: tt.err}
			rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f}), http.MethodPost, "/v1/campaigns/"+uuid.NewString()+"/votes",
				`{"candidate_id":"`+uuid.NewString()+`"}`, map[string]string{"Authorization": bearer("a"), HeaderIdempotencyKey: "k"})
			if rec.Code != tt.status || errorCode(t, rec) != tt.code {
				t.Fatalf("got %d %s, want %d %s", rec.Code, rec.Body, tt.status, tt.code)
			}
		})
	}
}

func TestListMyVotesCursorRoundTrip(t *testing.T) {
	next := voting.HistoryCursor{AcceptedAt: time.Date(2026, 12, 1, 1, 2, 3, 456000, time.UTC), VoteID: uuid.New()}
	f := &fakeVotes{page: voting.VotePage{Votes: []voting.Vote{{VoteID: uuid.New()}}, Next: &next}}
	h := NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: f})

	rec := do(t, h, http.MethodGet, "/v1/me/votes?limit=1", "", map[string]string{"Authorization": bearer("a")})
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d: %s", rec.Code, rec.Body)
	}
	var resp historyResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatal(err)
	}
	if resp.NextCursor == nil || len(resp.Votes) != 1 {
		t.Fatalf("unexpected response %s", rec.Body)
	}

	rec = do(t, h, http.MethodGet, "/v1/me/votes?cursor="+*resp.NextCursor, "", map[string]string{"Authorization": bearer("a")})
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d", rec.Code)
	}
	if f.gotQuery.After == nil || !f.gotQuery.After.AcceptedAt.Equal(next.AcceptedAt) || f.gotQuery.After.VoteID != next.VoteID {
		t.Fatalf("cursor not round-tripped: %+v", f.gotQuery.After)
	}
	if f.gotQuery.Limit != defaultHistoryLimit {
		t.Fatalf("limit = %d, want default", f.gotQuery.Limit)
	}
}

func TestListMyVotesRejectsBadParams(t *testing.T) {
	h := NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: &fakeVotes{}})
	for _, q := range []string{"limit=0", "limit=201", "limit=x", "cursor=bm90LWpzb24", "cursor=***", "campaign_id=nope"} {
		rec := do(t, h, http.MethodGet, "/v1/me/votes?"+q, "", map[string]string{"Authorization": bearer("a")})
		if rec.Code != http.StatusBadRequest {
			t.Errorf("%s: status = %d, want 400", q, rec.Code)
		}
	}
}

func TestInternalRoutesAreNotOnThePublicListener(t *testing.T) {
	for _, path := range []string{"/internal/v1/campaign-snapshots/" + uuid.NewString(),
		"/internal/v1/vote-attempts/" + uuid.NewString() + "/resolution"} {
		rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: &fakeVotes{}}), http.MethodGet, path, ``, nil)
		if rec.Code != http.StatusNotFound {
			t.Fatalf("%s: status = %d, want 404 on public router", path, rec.Code)
		}
	}
	rec := do(t, NewInternalRouter(InternalDeps{Token: testInternalToken}), http.MethodPut, "/internal/v1/campaign-snapshots/"+uuid.NewString(), `{}`, internalAuth)
	if rec.Code != http.StatusNotFound && rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("snapshot seeding must be off unless configured, got %d", rec.Code)
	}
}

type fakeResolver struct{ abandonAfter time.Duration }

func (f *fakeResolver) ResolveAttempt(_ context.Context, id uuid.UUID, abandonAfter time.Duration) (voting.Resolution, error) {
	f.abandonAfter = abandonAfter
	return voting.Resolution{AttemptID: id, Outcome: voting.ResolutionPending, Reason: "IN_PROGRESS"}, nil
}

func TestResolveAttemptEndpoint(t *testing.T) {
	f := &fakeResolver{}
	h := NewInternalRouter(InternalDeps{Token: testInternalToken, Attempts: f, AbandonAfter: 2 * time.Minute})
	rec := do(t, h, http.MethodGet, "/internal/v1/vote-attempts/"+uuid.NewString()+"/resolution", "", internalAuth)
	if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"outcome":"PENDING"`) || f.abandonAfter != 2*time.Minute {
		t.Fatalf("got %d %s (abandonAfter=%s)", rec.Code, rec.Body, f.abandonAfter)
	}
}

type fakeRanking struct {
	limit     int
	standings []ranking.Standing
}

func (f *fakeRanking) Live(_ context.Context, _ uuid.UUID, limit int, _ []uuid.UUID) (ranking.LiveView, error) {
	f.limit = limit
	return ranking.LiveView{Standings: f.standings, Source: "redis"}, nil
}

type fakeFinal struct{ err error }

func (f fakeFinal) FinalTally(_ context.Context, id uuid.UUID) (voting.FinalTally, error) {
	return voting.FinalTally{CampaignID: id, TallyVersion: 2, Checksum: "c"}, f.err
}

func (f fakeFinal) ResultOfficial(context.Context, uuid.UUID) (bool, error) { return true, nil }

type fakeIntegrity struct{}

func (fakeIntegrity) Scan(context.Context, uuid.UUID) (int, error) { return 0, nil }
func (fakeIntegrity) ListCases(context.Context, uuid.UUID, integrity.CaseStatus) ([]integrity.Case, error) {
	return nil, nil
}
func (fakeIntegrity) GetCase(context.Context, uuid.UUID) (integrity.Case, error) {
	return integrity.Case{}, nil
}
func (fakeIntegrity) Decide(context.Context, uuid.UUID, integrity.Decision) (integrity.Case, error) {
	return integrity.Case{}, nil
}

type fakeCorrections struct{}

func (fakeCorrections) InvalidateVote(context.Context, uuid.UUID, string, string) (voting.Invalidation, error) {
	return voting.Invalidation{}, nil
}

type fakeAudit struct{}

func (fakeAudit) TallyVersions(context.Context, uuid.UUID) ([]voting.TallyVersion, error) {
	return nil, nil
}

func (fakeAudit) Invalidations(context.Context, uuid.UUID, int64, int) ([]voting.InvalidationRecord, error) {
	return nil, nil
}

type fakeLimiter struct {
	allow bool
	err   error
}

func (f fakeLimiter) Allow(context.Context, string) (bool, time.Duration, error) {
	return f.allow, 300 * time.Millisecond, f.err
}

func TestRankingKinds(t *testing.T) {
	f := &fakeRanking{standings: []ranking.Standing{{Rank: 1, CandidateID: uuid.New(), Points: 9}}}
	h := NewRouter(Deps{Ranking: f, Final: fakeFinal{}})
	path := "/v1/campaigns/" + uuid.NewString() + "/ranking"

	rec := do(t, h, http.MethodGet, path, "", nil)
	var live rankingResponse
	if rec.Code != 200 || json.Unmarshal(rec.Body.Bytes(), &live) != nil || live.Kind != "LIVE" || live.Source != "redis" || f.limit != defaultRankingLimit {
		t.Fatalf("live: %d %s", rec.Code, rec.Body)
	}
	rec = do(t, h, http.MethodGet, path+"?kind=final", "", nil)
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), `"kind":"FINAL"`) || !strings.Contains(rec.Body.String(), `"tally_version":2`) {
		t.Fatalf("final: %d %s", rec.Code, rec.Body)
	}
	h = NewRouter(Deps{Final: fakeFinal{err: voting.ErrNoFinalTally}})
	if rec := do(t, h, http.MethodGet, path+"?kind=final", "", nil); rec.Code != 404 || errorCode(t, rec) != "NOT_FINALIZED" {
		t.Fatalf("not finalized: %d %s", rec.Code, rec.Body)
	}
	for _, q := range []string{"?limit=0", "?kind=best"} {
		if rec := do(t, NewRouter(Deps{Ranking: f}), http.MethodGet, path+q, "", nil); rec.Code != 400 {
			t.Errorf("%s: %d", q, rec.Code)
		}
	}
}

func TestRateLimitedVotes(t *testing.T) {
	path := "/v1/campaigns/" + uuid.NewString() + "/votes"
	body := `{"candidate_id":"` + uuid.NewString() + `"}`
	headers := map[string]string{"Authorization": bearer("a"), HeaderIdempotencyKey: "k"}
	vote := voting.Vote{VoteID: uuid.New()}
	accepted := voting.CastResult{Outcome: voting.OutcomeAccepted, Vote: &vote}

	rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: &fakeVotes{result: accepted}, Limiter: fakeLimiter{allow: false}}), http.MethodPost, path, body, headers)
	if rec.Code != 429 || rec.Header().Get("Retry-After") != "1" || errorCode(t, rec) != "RATE_LIMITED" {
		t.Fatalf("limited: %d %v %s", rec.Code, rec.Header(), rec.Body)
	}
	// Redis down: fail open.
	rec = do(t, NewRouter(Deps{Auth: testIssuer.Verifier(), Votes: &fakeVotes{result: accepted}, Limiter: fakeLimiter{err: errors.New("down")}}), http.MethodPost, path, body, headers)
	if rec.Code != 201 {
		t.Fatalf("fail open: %d", rec.Code)
	}
}

const testInternalToken = "internal-secret"

var internalAuth = map[string]string{InternalTokenHeader: testInternalToken}

func TestInternalAPINeedsTheToken(t *testing.T) {
	f := &fakeResolver{}
	h := NewInternalRouter(InternalDeps{Token: testInternalToken, Attempts: f, AbandonAfter: time.Minute})
	closed := NewInternalRouter(InternalDeps{Attempts: f, AbandonAfter: time.Minute}) // no token configured
	id := uuid.NewString()
	for _, path := range []string{"/internal/v1/vote-attempts/" + id + "/resolution", "//internal/v1/vote-attempts/" + id + "/resolution",
		"/v1/../internal/v1/vote-attempts/" + id + "/resolution"} {
		for name, headers := range map[string]map[string]string{"none": nil, "wrong": {InternalTokenHeader: "nope"}} {
			rec := do(t, h, http.MethodGet, path, "", headers)
			if rec.Code != http.StatusUnauthorized || errorCode(t, rec) != "INTERNAL_TOKEN_REQUIRED" {
				t.Errorf("%s with %s token: %d %s", path, name, rec.Code, rec.Body)
			}
		}
		if rec := do(t, closed, http.MethodGet, path, "", internalAuth); rec.Code != http.StatusUnauthorized {
			t.Errorf("%s without a configured token: %d, want 401", path, rec.Code)
		}
	}
	if rec := do(t, h, http.MethodGet, "/healthz", "", nil); rec.Code != http.StatusOK {
		t.Errorf("healthz must stay open for probes, got %d", rec.Code)
	}
	if rec := do(t, h, http.MethodGet, "/metrics", "", nil); rec.Code != http.StatusOK {
		t.Errorf("metrics must stay open for scrapers, got %d", rec.Code)
	}
}

type fakeNames struct {
	names voting.CampaignNames
	err   error
	calls int
}

func (f *fakeNames) CampaignNames(context.Context, uuid.UUID) (voting.CampaignNames, error) {
	f.calls++
	return f.names, f.err
}

func TestLiveRankingCarriesNamesWhenKnown(t *testing.T) {
	named, unnamed := uuid.New(), uuid.New()
	rk := &fakeRanking{standings: []ranking.Standing{{Rank: 1, CandidateID: named, Points: 5}, {Rank: 2, CandidateID: unnamed, Points: 1}}}
	names := &fakeNames{names: voting.CampaignNames{Name: "Song of the year", Candidates: map[uuid.UUID]string{named: "Alpha"}}}
	h := NewRouter(Deps{Ranking: rk, Names: names})

	rec := do(t, h, http.MethodGet, "/v1/campaigns/"+uuid.NewString()+"/ranking", "", nil)
	var body struct {
		CampaignName string `json:"campaign_name"`
		Standings    []struct {
			CandidateID uuid.UUID `json:"candidate_id"`
			Name        string    `json:"name"`
			Points      int64     `json:"points"`
		} `json:"standings"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil || rec.Code != http.StatusOK {
		t.Fatalf("%d %s (%v)", rec.Code, rec.Body, err)
	}
	if body.CampaignName != "Song of the year" || body.Standings[0].Name != "Alpha" || body.Standings[1].Name != "" || body.Standings[0].Points != 5 {
		t.Fatalf("body = %+v", body)
	}
	if strings.Contains(rec.Body.String(), `"name":""`) {
		t.Fatalf("an unknown name must be absent, not empty: %s", rec.Body)
	}
}

func TestRankingStillAnswersWhenNamesAreUnavailable(t *testing.T) {
	rk := &fakeRanking{standings: []ranking.Standing{{Rank: 1, CandidateID: uuid.New(), Points: 5}}}
	for _, err := range []error{errors.New("db down"), voting.ErrCampaignNotFound} {
		h := NewRouter(Deps{Ranking: rk, Names: &fakeNames{err: err}})
		rec := do(t, h, http.MethodGet, "/v1/campaigns/"+uuid.NewString()+"/ranking", "", nil)
		if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"points":5`) {
			t.Fatalf("names error %v: %d %s", err, rec.Code, rec.Body)
		}
	}
}

func TestCachedNamesReadsOncePerTTLAndRemembersUnknownCampaigns(t *testing.T) {
	id := uuid.New()
	src := &fakeNames{names: voting.CampaignNames{Name: "X"}}
	now := time.Now()
	c := NewCachedNames(src, 10*time.Second).(*cachedNames)
	c.now = func() time.Time { return now }
	for range 3 {
		if n, err := c.CampaignNames(context.Background(), id); err != nil || n.Name != "X" {
			t.Fatalf("%+v %v", n, err)
		}
	}
	if src.calls != 1 {
		t.Fatalf("source read %d times, want 1", src.calls)
	}
	now = now.Add(11 * time.Second)
	_, _ = c.CampaignNames(context.Background(), id)
	if src.calls != 2 {
		t.Fatalf("after the ttl the source is read again, calls = %d", src.calls)
	}

	now, src.err = now.Add(11*time.Second), errors.New("db down")
	if n, err := c.CampaignNames(context.Background(), id); err != nil || n.Name != "X" {
		t.Fatalf("the last known names stay in use while the source fails: %+v %v", n, err)
	}

	missing := &fakeNames{err: voting.ErrCampaignNotFound}
	c2 := NewCachedNames(missing, time.Minute)
	for range 3 {
		if _, err := c2.CampaignNames(context.Background(), id); !errors.Is(err, voting.ErrCampaignNotFound) {
			t.Fatalf("err = %v", err)
		}
	}
	if missing.calls != 1 {
		t.Fatalf("an unknown campaign must be remembered too, source read %d times", missing.calls)
	}
	broken := &fakeNames{err: errors.New("db down")}
	c3 := NewCachedNames(broken, time.Minute)
	_, _ = c3.CampaignNames(context.Background(), id)
	_, _ = c3.CampaignNames(context.Background(), id)
	if broken.calls != 2 {
		t.Fatalf("a failure must not be cached, source read %d times", broken.calls)
	}
}

type fakeQuota struct {
	gotCampaign uuid.UUID
	gotActor    string
	view        voting.QuotaView
	err         error
}

func (f *fakeQuota) ActorQuota(_ context.Context, campaignID uuid.UUID, actorID string) (voting.QuotaView, error) {
	f.gotCampaign, f.gotActor = campaignID, actorID
	return f.view, f.err
}

func TestMyQuotaIsForTheTokenSubject(t *testing.T) {
	q := &fakeQuota{view: voting.QuotaView{MinIdentity: voting.IdentityAccount, Free: voting.FreeQuota{QuotaBudget: voting.QuotaBudget{Limit: 10, Used: 4, Remaining: 6}}}}
	h := NewRouter(Deps{Auth: testIssuer.Verifier(), Quota: q})
	id := uuid.New()
	path := "/v1/campaigns/" + id.String() + "/me/quota"

	if rec := do(t, h, http.MethodGet, path, "", nil); rec.Code != http.StatusUnauthorized {
		t.Fatalf("without a token: %d", rec.Code)
	}
	rec := do(t, h, http.MethodGet, path, "", map[string]string{"Authorization": bearer("acc-1")})
	if rec.Code != http.StatusOK || q.gotActor != "acc-1" || q.gotCampaign != id {
		t.Fatalf("%d %s (actor %q)", rec.Code, rec.Body, q.gotActor)
	}
	if !strings.Contains(rec.Body.String(), `"remaining":6`) || !strings.Contains(rec.Body.String(), `"identity_allowed":true`) {
		t.Fatalf("body = %s", rec.Body)
	}
	// an unverified account is told it may not vote in a VERIFIED_ACCOUNT campaign
	q.view.MinIdentity = voting.IdentityVerifiedAccount
	unverified := map[string]string{"Authorization": bearer("acc-2")}
	if rec := do(t, h, http.MethodGet, path, "", unverified); !strings.Contains(rec.Body.String(), `"identity_allowed":false`) {
		t.Fatalf("unverified body = %s", rec.Body)
	}
	q.view.MinIdentity = voting.IdentityAccount
	// step-up email OTP requirement toggles identity_allowed based on otp_verified_at freshness
	q.view.OtpMaxAge = 300
	if rec := do(t, h, http.MethodGet, path, "", map[string]string{"Authorization": bearer("acc-no-otp")}); !strings.Contains(rec.Body.String(), `"identity_allowed":false`) || !strings.Contains(rec.Body.String(), `"otp_max_age_seconds":300`) {
		t.Fatalf("missing otp_verified_at body = %s", rec.Body)
	}
	freshTok := "Bearer " + testIssuer.OtpVerified("acc-otp", time.Now().Add(-30*time.Second))
	if rec := do(t, h, http.MethodGet, path, "", map[string]string{"Authorization": freshTok}); !strings.Contains(rec.Body.String(), `"identity_allowed":true`) {
		t.Fatalf("fresh otp_verified_at body = %s", rec.Body)
	}
	staleTok := "Bearer " + testIssuer.OtpVerified("acc-otp-stale", time.Now().Add(-10*time.Minute))
	if rec := do(t, h, http.MethodGet, path, "", map[string]string{"Authorization": staleTok}); !strings.Contains(rec.Body.String(), `"identity_allowed":false`) {
		t.Fatalf("stale otp_verified_at body = %s", rec.Body)
	}
	q.view.OtpMaxAge = 0
	if rec := do(t, h, http.MethodGet, "/v1/campaigns/nope/me/quota", "", map[string]string{"Authorization": bearer("a")}); rec.Code != http.StatusBadRequest {
		t.Fatalf("bad campaign id: %d", rec.Code)
	}
	q.err = voting.ErrCampaignNotFound
	if rec := do(t, h, http.MethodGet, path, "", map[string]string{"Authorization": bearer("a")}); rec.Code != http.StatusNotFound || errorCode(t, rec) != "CAMPAIGN_NOT_FOUND" {
		t.Fatalf("unknown campaign: %d %s", rec.Code, rec.Body)
	}
	q.err = errors.New("db down")
	if rec := do(t, h, http.MethodGet, path, "", map[string]string{"Authorization": bearer("a")}); rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("db down: %d", rec.Code)
	}
	if rec := do(t, NewRouter(Deps{Auth: testIssuer.Verifier()}), http.MethodGet, path, "", map[string]string{"Authorization": bearer("a")}); rec.Code != http.StatusNotFound {
		t.Fatalf("without a quota reader the route does not exist: %d", rec.Code)
	}
}

type fakeFinalTally struct{ tally voting.FinalTally }

func (f fakeFinalTally) FinalTally(context.Context, uuid.UUID) (voting.FinalTally, error) {
	return f.tally, nil
}

func (f fakeFinalTally) ResultOfficial(context.Context, uuid.UUID) (bool, error) { return true, nil }

func TestFinalRankingCarriesNamesAndKeepsTheTallyFields(t *testing.T) {
	named := uuid.New()
	tally := voting.FinalTally{TallyVersion: 2, Checksum: "abc", Standings: []voting.FinalStanding{{Rank: 1, CandidateID: named, Points: 7}, {Rank: 2, CandidateID: uuid.New(), Points: 3}}}
	names := &fakeNames{names: voting.CampaignNames{Name: "Song", Candidates: map[uuid.UUID]string{named: "Alpha"}}}
	h := NewRouter(Deps{Final: fakeFinalTally{tally}, Names: names})
	rec := do(t, h, http.MethodGet, "/v1/campaigns/"+uuid.NewString()+"/ranking?kind=final", "", nil)
	var body struct {
		Kind         string `json:"kind"`
		CampaignName string `json:"campaign_name"`
		TallyVersion int    `json:"tally_version"`
		Checksum     string `json:"checksum"`
		Standings    []struct {
			Name   string `json:"name"`
			Points int64  `json:"points"`
			Rank   int64  `json:"rank"`
		} `json:"standings"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil || rec.Code != http.StatusOK {
		t.Fatalf("%d %s (%v)", rec.Code, rec.Body, err)
	}
	if body.Kind != "FINAL" || body.CampaignName != "Song" || body.TallyVersion != 2 || body.Checksum != "abc" ||
		len(body.Standings) != 2 || body.Standings[0].Name != "Alpha" || body.Standings[0].Points != 7 || body.Standings[1].Name != "" {
		t.Fatalf("body = %+v\n%s", body, rec.Body)
	}
	if strings.Count(rec.Body.String(), `"standings"`) != 1 {
		t.Fatalf("standings must appear once: %s", rec.Body)
	}
}
