package httpapi

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/auth"
	"github.com/votee/voting-service/internal/platform/metrics"
	"github.com/votee/voting-service/internal/voting"
)

const (
	// HeaderIdempotencyKey is required for vote commands.
	HeaderIdempotencyKey = "Idempotency-Key"
	// HeaderReplayed is set to "true" when a response is replayed from an idempotency record.
	HeaderReplayed = "Idempotent-Replayed"

	defaultHistoryLimit = 50
	maxHistoryLimit     = 200
)

type castVoteRequest struct {
	CandidateID uuid.UUID `json:"candidate_id"`
	VoteCount   *int      `json:"vote_count"`
	VoteType    *string   `json:"vote_type"`
}

type voteResponse struct {
	Status                  string    `json:"status"`
	VoteID                  uuid.UUID `json:"vote_id"`
	CampaignID              uuid.UUID `json:"campaign_id"`
	CandidateID             uuid.UUID `json:"candidate_id"`
	VoteType                string    `json:"vote_type"`
	VoteCount               int       `json:"vote_count"`
	Points                  int       `json:"points"`
	AcceptedAt              time.Time `json:"accepted_at"`
	CampaignSnapshotVersion int64     `json:"campaign_snapshot_version"`
	RuleSetVersion          int       `json:"rule_set_version"`
}

func toVoteResponse(v voting.Vote) voteResponse {
	return voteResponse{
		Status: string(voting.OutcomeAccepted), VoteID: v.VoteID, CampaignID: v.CampaignID,
		CandidateID: v.CandidateID, VoteType: string(v.VoteType), VoteCount: v.VoteCount, Points: v.Points,
		AcceptedAt: v.AcceptedAt, CampaignSnapshotVersion: v.CampaignSnapshotVersion, RuleSetVersion: v.RuleSetVersion,
	}
}

// principal verifies the Bearer token of the request locally (no call to identity-service) and
// answers 401 itself when there is no valid token.
func (h *handlers) principal(w http.ResponseWriter, r *http.Request) (auth.Principal, bool) {
	if h.deps.Auth != nil {
		if token, ok := bearerToken(r); ok {
			p, err := h.deps.Auth.Verify(r.Context(), token)
			if err == nil {
				return p, true
			}
			h.log.Debug("token rejected", "error", err)
			writeError(w, http.StatusUnauthorized, "UNAUTHENTICATED", "the access token is not valid")
			return auth.Principal{}, false
		}
	}
	writeError(w, http.StatusUnauthorized, "UNAUTHENTICATED", "a Bearer access token is required")
	return auth.Principal{}, false
}

func bearerToken(r *http.Request) (string, bool) {
	const prefix = "bearer "
	h := r.Header.Get("Authorization")
	if len(h) <= len(prefix) || !strings.EqualFold(h[:len(prefix)], prefix) {
		return "", false
	}
	return strings.TrimSpace(h[len(prefix):]), true
}

func (h *handlers) castVote(w http.ResponseWriter, r *http.Request) {
	who, ok := h.principal(w, r)
	if !ok {
		return
	}
	actorID := who.Subject
	campaignID, err := uuid.Parse(r.PathValue("campaignID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign id must be a UUID")
		return
	}
	if h.deps.Limiter != nil {
		allowed, retryAfter, err := h.deps.Limiter.Allow(r.Context(), actorID)
		if err != nil {
			// Fail open: rate limiting protects capacity, correctness lives in PostgreSQL.
			metrics.RateLimiterErrors.Inc()
			h.log.Warn("rate limiter unavailable; allowing request", "error", err)
		} else if !allowed {
			metrics.RateLimited.Inc()
			w.Header().Set("Retry-After", strconv.Itoa(max(1, int(retryAfter.Round(time.Second)/time.Second))))
			writeError(w, http.StatusTooManyRequests, "RATE_LIMITED", "too many vote requests; slow down")
			return
		}
	}
	signals := h.deps.Signals.Signals(r, who)
	if !h.requireProof(w, r, signals) {
		return
	}
	key := r.Header.Get(HeaderIdempotencyKey)
	if key == "" {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", HeaderIdempotencyKey+" header is required")
		return
	}
	var req castVoteRequest
	if err := decodeJSON(w, r, 4<<10, &req); err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "malformed JSON body: "+err.Error())
		return
	}

	cmd := voting.CastVoteCommand{
		ActorID:          actorID,
		Identity:         who.Level,
		AccountCreatedAt: who.AccountCreatedAt,
		OtpVerifiedAt:    who.OtpVerifiedAt,
		Signals:          signals,
		CampaignID:       campaignID,
		CandidateID:      req.CandidateID,
		VoteType:         voting.VoteFree,
		VoteCount:        1,
		IdempotencyKey:   key,
	}
	if req.VoteCount != nil {
		cmd.VoteCount = *req.VoteCount
	}
	if req.VoteType != nil {
		cmd.VoteType = voting.VoteType(*req.VoteType)
	}

	res, err := h.deps.Votes.CastVote(r.Context(), cmd)
	if err != nil {
		metrics.Votes.WithLabelValues(voteTypeLabel(cmd.VoteType), "ERROR", "", "false").Inc()
		h.writeVoteError(w, r, err)
		return
	}
	metrics.Votes.WithLabelValues(voteTypeLabel(cmd.VoteType), string(res.Outcome), string(res.Rejection), strconv.FormatBool(res.Replayed)).Inc()
	if res.Replayed {
		w.Header().Set(HeaderReplayed, "true")
	}
	switch res.Outcome {
	case voting.OutcomeAccepted:
		writeJSON(w, http.StatusCreated, toVoteResponse(*res.Vote))
	case voting.OutcomeRejected:
		writeError(w, http.StatusConflict, string(res.Rejection), res.Rejection.Message())
	default:
		h.log.Error("unknown cast outcome", "outcome", res.Outcome)
		writeError(w, http.StatusInternalServerError, "INTERNAL", "internal error")
	}
}

// voteTypeLabel keeps the metric's cardinality bounded: vote_type is the client's text until it is validated.
func voteTypeLabel(t voting.VoteType) string {
	if t != voting.VoteFree && t != voting.VotePaid {
		return "INVALID"
	}
	return string(t)
}

func (h *handlers) writeVoteError(w http.ResponseWriter, r *http.Request, err error) {
	var ve *voting.ValidationError
	var ad *voting.AccessDeniedError
	var otpReq *voting.OtpRequiredError
	switch {
	case errors.As(err, &ve):
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", ve.Reason)
	case errors.As(err, &ad):
		writeError(w, http.StatusForbidden, ad.Code(), ad.Error())
	case errors.As(err, &otpReq):
		writeJSON(w, http.StatusPreconditionRequired, map[string]any{
			"error": errorDetail{Code: "EMAIL_OTP_REQUIRED", Message: otpReq.Error()},
			"challenge": map[string]any{
				"channel":         "EMAIL",
				"action":          "STEP_UP",
				"max_age_seconds": otpReq.MaxAgeSeconds,
			},
		})
	case errors.Is(err, voting.ErrCampaignNotFound):
		writeError(w, http.StatusNotFound, "CAMPAIGN_NOT_FOUND", err.Error())
	case errors.Is(err, voting.ErrCandidateNotFound):
		writeError(w, http.StatusNotFound, "CANDIDATE_NOT_FOUND", err.Error())
	case errors.Is(err, voting.ErrIdempotencyKeyReused):
		writeError(w, http.StatusUnprocessableEntity, "IDEMPOTENCY_KEY_REUSED", err.Error())
	case errors.Is(err, voting.ErrPaidVotingUnavailable):
		writeError(w, http.StatusBadRequest, "PAID_VOTING_UNAVAILABLE", err.Error())
	case errors.Is(err, voting.ErrCreditUnavailable):
		// Nothing was reserved; the attempt stays pending and the same key resumes it.
		w.Header().Set("Retry-After", "5")
		writeError(w, http.StatusServiceUnavailable, "CREDIT_UNAVAILABLE",
			"paid voting is temporarily unavailable; retrying with the same Idempotency-Key is safe")
	default:
		// Either nothing was committed or the commit result was lost; in both cases a retry
		// with the same idempotency key yields exactly one outcome.
		h.log.Error("cast vote failed", "error", err, "path", r.URL.Path)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE",
			"the outcome is unknown; retrying with the same Idempotency-Key is safe")
	}
}

type historyResponse struct {
	Votes      []voteResponse `json:"votes"`
	NextCursor *string        `json:"next_cursor"`
}

type cursorToken struct {
	AcceptedAt time.Time `json:"t"`
	VoteID     uuid.UUID `json:"id"`
}

func encodeCursor(c voting.HistoryCursor) string {
	b, _ := json.Marshal(cursorToken{AcceptedAt: c.AcceptedAt, VoteID: c.VoteID})
	return base64.RawURLEncoding.EncodeToString(b)
}

func decodeCursor(s string) (*voting.HistoryCursor, error) {
	b, err := base64.RawURLEncoding.DecodeString(s)
	if err != nil {
		return nil, err
	}
	var t cursorToken
	if err := json.Unmarshal(b, &t); err != nil {
		return nil, err
	}
	if t.VoteID == uuid.Nil || t.AcceptedAt.IsZero() {
		return nil, errors.New("incomplete cursor")
	}
	return &voting.HistoryCursor{AcceptedAt: t.AcceptedAt, VoteID: t.VoteID}, nil
}

func (h *handlers) listMyVotes(w http.ResponseWriter, r *http.Request) {
	who, ok := h.principal(w, r)
	if !ok {
		return
	}
	q := voting.HistoryQuery{ActorID: who.Subject, Limit: defaultHistoryLimit}
	params := r.URL.Query()
	if raw := params.Get("campaign_id"); raw != "" {
		id, err := uuid.Parse(raw)
		if err != nil {
			writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign_id must be a UUID")
			return
		}
		q.CampaignID = &id
	}
	if raw := params.Get("limit"); raw != "" {
		n, err := strconv.Atoi(raw)
		if err != nil || n < 1 || n > maxHistoryLimit {
			writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "limit must be between 1 and "+strconv.Itoa(maxHistoryLimit))
			return
		}
		q.Limit = n
	}
	if raw := params.Get("cursor"); raw != "" {
		c, err := decodeCursor(raw)
		if err != nil {
			writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "invalid cursor")
			return
		}
		q.After = c
	}

	page, err := h.deps.Votes.ListActorVotes(r.Context(), q)
	if err != nil {
		h.log.Error("list votes failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	resp := historyResponse{Votes: make([]voteResponse, 0, len(page.Votes))}
	for _, v := range page.Votes {
		resp.Votes = append(resp.Votes, toVoteResponse(v))
	}
	if page.Next != nil {
		s := encodeCursor(*page.Next)
		resp.NextCursor = &s
	}
	writeJSON(w, http.StatusOK, resp)
}

func (h *internalHandlers) putCampaignSnapshot(w http.ResponseWriter, r *http.Request) {
	campaignID, err := uuid.Parse(r.PathValue("campaignID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign id must be a UUID")
		return
	}
	var snap voting.CampaignSnapshot
	if err := decodeJSON(w, r, 1<<20, &snap); err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "malformed JSON body: "+err.Error())
		return
	}
	if snap.CampaignID != uuid.Nil && snap.CampaignID != campaignID {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign_id in body does not match path")
		return
	}
	snap.CampaignID = campaignID

	applied, err := h.deps.Snapshots.ApplyCampaignSnapshot(r.Context(), snap)
	var ve *voting.ValidationError
	switch {
	case errors.As(err, &ve):
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", ve.Reason)
	case err != nil:
		h.log.Error("apply snapshot failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
	default:
		writeJSON(w, http.StatusOK, map[string]bool{"applied": applied})
	}
}

func (h *internalHandlers) resolveAttempt(w http.ResponseWriter, r *http.Request) {
	id, err := uuid.Parse(r.PathValue("attemptID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "attempt id must be a UUID")
		return
	}
	res, err := h.deps.Attempts.ResolveAttempt(r.Context(), id, h.deps.AbandonAfter)
	if err != nil {
		// credit-service must keep the reservation and ask again later.
		h.log.Error("resolve attempt failed", "attempt", id, "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	writeJSON(w, http.StatusOK, resolutionResponse{AttemptID: res.AttemptID, Outcome: string(res.Outcome), Reason: res.Reason})
}

// resolutionResponse is read by credit-service's expiry job.
type resolutionResponse struct {
	AttemptID uuid.UUID `json:"attempt_id"`
	Outcome   string    `json:"outcome"`
	Reason    string    `json:"reason"`
}

type invalidateRequest struct {
	Reason string `json:"reason"`
}

// invalidateVote answers POST /v1/votes/{voteID}/invalidate {reason} to an administrator, whose token subject is
// recorded with the invalidation. Repeating it changes nothing.
func (h *handlers) invalidateVote(w http.ResponseWriter, r *http.Request) {
	by, ok := h.admin(w, r)
	if !ok {
		return
	}
	id, err := uuid.Parse(r.PathValue("voteID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "vote id must be a UUID")
		return
	}
	var req invalidateRequest
	if err := decodeJSON(w, r, 4<<10, &req); err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "malformed JSON body")
		return
	}
	if strings.TrimSpace(req.Reason) == "" {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "reason is required")
		return
	}
	res, err := h.deps.Corrections.InvalidateVote(r.Context(), id, by, req.Reason)
	var ve *voting.ValidationError
	switch {
	case errors.As(err, &ve):
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", ve.Reason)
	case errors.Is(err, voting.ErrVoteNotFound):
		writeError(w, http.StatusNotFound, "VOTE_NOT_FOUND", err.Error())
	case err != nil:
		h.log.Error("invalidate vote failed", "vote", id, "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
	default:
		writeJSON(w, http.StatusOK, res)
	}
}
