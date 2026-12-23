// Package httpapi exposes the Voting Core HTTP API.
package httpapi

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"log/slog"
	"net/http"
	"path"
	"strconv"
	"strings"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/auth"
	"github.com/votee/voting-service/internal/platform/metrics"
	"github.com/votee/voting-service/internal/ranking"
	"github.com/votee/voting-service/internal/voting"
)

// VoteService is the vote use-case boundary used by the HTTP layer.
type VoteService interface {
	CastVote(ctx context.Context, cmd voting.CastVoteCommand) (voting.CastResult, error)
	ListActorVotes(ctx context.Context, q voting.HistoryQuery) (voting.VotePage, error)
}

// SnapshotService applies campaign snapshots (internal API, development seeding only).
type SnapshotService interface {
	ApplyCampaignSnapshot(ctx context.Context, snap voting.CampaignSnapshot) (bool, error)
}

// AttemptResolver answers credit-service about expired reservations (internal API).
type AttemptResolver interface {
	ResolveAttempt(ctx context.Context, attemptID uuid.UUID, abandonAfter time.Duration) (voting.Resolution, error)
}

// RankingService reads live rankings (eventually consistent) without the withdrawn candidates.
type RankingService interface {
	Live(ctx context.Context, campaignID uuid.UUID, limit int, withdrawn []uuid.UUID) (ranking.LiveView, error)
}

// FinalTallyService reads final rankings (versioned, authoritative) and whether the result is official yet.
type FinalTallyService interface {
	FinalTally(ctx context.Context, campaignID uuid.UUID) (voting.FinalTally, error)
	ResultOfficial(ctx context.Context, campaignID uuid.UUID) (bool, error)
}

// FrozenRankingService serves the public ranking while a campaign's ranking is frozen.
type FrozenRankingService interface {
	FrozenRanking(ctx context.Context, campaignID uuid.UUID, limit int) (voting.FrozenRanking, error)
}

// AuditReader serves read-only audit data to auditors and administrators.
type AuditReader interface {
	TallyVersions(ctx context.Context, campaignID uuid.UUID) ([]voting.TallyVersion, error)
	Invalidations(ctx context.Context, campaignID uuid.UUID, afterEntryID int64, limit int) ([]voting.InvalidationRecord, error)
}

// RateLimiter limits vote requests per actor. Errors fail open.
type RateLimiter interface {
	Allow(ctx context.Context, key string) (bool, time.Duration, error)
}

// VoteCorrector invalidates accepted votes for administrators.
type VoteCorrector interface {
	InvalidateVote(ctx context.Context, voteID uuid.UUID, by, reason string) (voting.Invalidation, error)
}

// NameDirectory resolves the display names of a campaign and its candidates (from the campaign snapshot).
type NameDirectory interface {
	CampaignNames(ctx context.Context, campaignID uuid.UUID) (voting.CampaignNames, error)
}

// QuotaReader answers what an actor may still vote in a campaign (read-only).
type QuotaReader interface {
	ActorQuota(ctx context.Context, campaignID uuid.UUID, actorID string) (voting.QuotaView, error)
}

// Pinger reports readiness of a dependency.
type Pinger interface {
	Ping(ctx context.Context) error
}

// Authenticator verifies access tokens locally.
type Authenticator interface {
	Verify(ctx context.Context, token string) (auth.Principal, error)
}

// Deps are the collaborators of the public HTTP API. Nil services disable their routes. Without
// Auth, every authenticated route answers 401.
type Deps struct {
	Auth    Authenticator
	Votes   VoteService
	Ranking RankingService
	Final   FinalTallyService
	Frozen  FrozenRankingService // nil: rankings are never frozen
	Audit   AuditReader          // nil disables /v1/audit/**
	// Integrity serves the review queue to auditors and its cases to administrators; nil disables
	// /v1/audit/campaigns/{id}/cases and /v1/integrity/**.
	Integrity IntegrityReview
	// Corrections invalidates votes for administrators; nil disables /v1/votes/{id}/invalidate.
	Corrections VoteCorrector
	// Signals derives pseudonymous request signals for accepted votes; nil records none.
	Signals *SignalSource
	// Pow asks risky vote requests for a proof of work; nil never does.
	Pow     *PowGate
	Names   NameDirectory // optional: without it rankings carry ids only
	Quota   QuotaReader   // nil disables /me/quota
	Limiter RateLimiter
	Ready   Pinger
	Logger  *slog.Logger
}

// InternalTokenHeader carries the secret that other Votee services send to the internal API.
const InternalTokenHeader = "X-Votee-Internal-Token"

// InternalDeps are the collaborators of the internal API, served on a separate listener that
// is reachable only by other Votee services.
type InternalDeps struct {
	Token        string          // required on /internal/**; an empty token closes them all
	Snapshots    SnapshotService // nil unless development seeding is enabled
	Attempts     AttemptResolver
	AbandonAfter time.Duration
	Integrity    IntegrityReview // nil disables /internal/v1/integrity/**
	Logger       *slog.Logger
}

// NewRouter builds the HTTP handler for voting-api.
func NewRouter(d Deps) http.Handler {
	if d.Logger == nil {
		d.Logger = slog.New(slog.DiscardHandler)
	}
	h := &handlers{deps: d, log: d.Logger}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", h.health)
	mux.HandleFunc("GET /readyz", h.ready)
	if d.Votes != nil {
		mux.HandleFunc("POST /v1/campaigns/{campaignID}/votes", h.castVote)
		mux.HandleFunc("GET /v1/me/votes", h.listMyVotes)
	}
	if d.Quota != nil {
		mux.HandleFunc("GET /v1/campaigns/{campaignID}/me/quota", h.myQuota)
	}
	if d.Ranking != nil || d.Final != nil {
		mux.HandleFunc("GET /v1/campaigns/{campaignID}/ranking", h.ranking)
	}
	if d.Audit != nil {
		mux.HandleFunc("GET /v1/audit/campaigns/{campaignID}/tallies", h.auditTallies)
		mux.HandleFunc("GET /v1/audit/campaigns/{campaignID}/invalidations", h.auditInvalidations)
	}
	if d.Integrity != nil {
		mux.HandleFunc("GET /v1/audit/campaigns/{campaignID}/cases", h.auditCases)
		mux.HandleFunc("GET /v1/integrity/cases/{caseID}", h.getCase)
		mux.HandleFunc("POST /v1/integrity/cases/{caseID}/decision", h.decideCase)
	}
	if d.Corrections != nil {
		mux.HandleFunc("POST /v1/votes/{voteID}/invalidate", h.invalidateVote)
	}
	if d.Pow != nil {
		mux.HandleFunc("GET /v1/pow/challenge", h.powChallenge)
	}
	registerAPIDocs(mux)
	return withRecovery(d.Logger, withAccessLog(d.Logger, mux))
}

// NewInternalRouter builds the handler for the internal listener.
func NewInternalRouter(d InternalDeps) http.Handler {
	if d.Logger == nil {
		d.Logger = slog.New(slog.DiscardHandler)
	}
	h := &internalHandlers{deps: d, log: d.Logger}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", (&handlers{}).health)
	mux.Handle("GET /metrics", metrics.Handler())
	if d.Snapshots != nil {
		mux.HandleFunc("PUT /internal/v1/campaign-snapshots/{campaignID}", h.putCampaignSnapshot)
	}
	if d.Attempts != nil {
		mux.HandleFunc("GET /internal/v1/vote-attempts/{attemptID}/resolution", h.resolveAttempt)
	}
	if d.Integrity != nil {
		mux.HandleFunc("GET /internal/v1/integrity/campaigns/{campaignID}/cases", h.listCases)
		mux.HandleFunc("POST /internal/v1/integrity/campaigns/{campaignID}/scan", h.scanCampaign)
	}
	return withRecovery(d.Logger, withAccessLog(d.Logger, withInternalToken(d.Token, mux)))
}

type handlers struct {
	deps Deps
	log  *slog.Logger
}

type internalHandlers struct {
	deps InternalDeps
	log  *slog.Logger
}

func (h *handlers) health(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func (h *handlers) ready(w http.ResponseWriter, r *http.Request) {
	if h.deps.Ready != nil {
		ctx, cancel := context.WithTimeout(r.Context(), 2*time.Second)
		defer cancel()
		if err := h.deps.Ready.Ping(ctx); err != nil {
			writeError(w, http.StatusServiceUnavailable, "NOT_READY", "database unavailable")
			return
		}
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "ready"})
}

type errorBody struct {
	Error errorDetail `json:"error"`
}

type errorDetail struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

func writeError(w http.ResponseWriter, status int, code, message string) {
	writeJSON(w, status, errorBody{Error: errorDetail{Code: code, Message: message}})
}

func writeJSON(w http.ResponseWriter, status int, body any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(body)
}

func decodeJSON(w http.ResponseWriter, r *http.Request, maxBytes int64, dst any) error {
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, maxBytes))
	dec.DisallowUnknownFields()
	return dec.Decode(dst)
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (s *statusRecorder) WriteHeader(code int) {
	s.status = code
	s.ResponseWriter.WriteHeader(code)
}

func withAccessLog(log *slog.Logger, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
		next.ServeHTTP(rec, r)
		elapsed := time.Since(start)
		route := r.Pattern // matched mux pattern: bounded label cardinality
		if route == "" {
			route = "unmatched"
		}
		metrics.HTTPRequests.WithLabelValues(r.Method, route, strconv.Itoa(rec.status)).Inc()
		metrics.HTTPDuration.WithLabelValues(r.Method, route).Observe(elapsed.Seconds())
		log.Debug("http request", "method", r.Method, "path", r.URL.Path, "status", rec.status,
			"duration_ms", elapsed.Milliseconds())
	})
}

func withRecovery(log *slog.Logger, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			if v := recover(); v != nil {
				if v == http.ErrAbortHandler {
					panic(v)
				}
				log.Error("panic in handler", "panic", v, "path", r.URL.Path)
				writeError(w, http.StatusInternalServerError, "INTERNAL", "internal error")
			}
		}()
		next.ServeHTTP(w, r)
	})
}

// withInternalToken requires the shared secret on every /internal/** request. /healthz and /metrics stay open for
// probes and scrapers on the private network. The path is cleaned before it is compared, so //internal/... cannot
// skip the check.
func withInternalToken(token string, next http.Handler) http.Handler {
	want := []byte(token)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p := path.Clean("/" + r.URL.Path)
		if p == "/internal" || strings.HasPrefix(p, "/internal/") {
			got := []byte(r.Header.Get(InternalTokenHeader))
			if len(want) == 0 || subtle.ConstantTimeCompare(got, want) != 1 {
				writeError(w, http.StatusUnauthorized, "INTERNAL_TOKEN_REQUIRED", "this endpoint is for other Votee services")
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}
