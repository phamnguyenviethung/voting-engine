package httpapi

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/netip"
	"strings"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/asn"
	"github.com/votee/voting-service/internal/auth"
	"github.com/votee/voting-service/internal/integrity"
	"github.com/votee/voting-service/internal/voting"
)

// IntegrityReview is the review queue: cases opened by the detectors and operators' decisions on them.
type IntegrityReview interface {
	Scan(ctx context.Context, campaignID uuid.UUID) (int, error)
	ListCases(ctx context.Context, campaignID uuid.UUID, status integrity.CaseStatus) ([]integrity.Case, error)
	GetCase(ctx context.Context, caseID uuid.UUID) (integrity.Case, error)
	Decide(ctx context.Context, caseID uuid.UUID, d integrity.Decision) (integrity.Case, error)
}

// SignalSource derives the pseudonymous signals of a vote request.
type SignalSource struct {
	ASN            *asn.DB // optional offline ASN database
	Secret         []byte  // hashes client networks; nil records no signals
	ClientIPHeader string  // header the gateway sets with the client address (the last entry of a list); empty: the TCP peer
}

// Signals returns the request's signals, or nil when signals are disabled.
func (s *SignalSource) Signals(r *http.Request, who auth.Principal) *voting.RequestSignals {
	if s == nil || len(s.Secret) == 0 {
		return nil
	}
	addr := ""
	if s.ClientIPHeader != "" {
		// A list (X-Forwarded-For) ends with the address the last proxy, our gateway, saw; earlier entries are the
		// client's word.
		v := r.Header.Get(s.ClientIPHeader)
		addr = strings.TrimSpace(v[strings.LastIndex(v, ",")+1:])
	} else if host, _, err := net.SplitHostPort(r.RemoteAddr); err == nil {
		addr = host
	}
	signals := &voting.RequestSignals{
		ActorType: who.ActorType, AccountCreatedAt: who.AccountCreatedAt,
		NetworkKey: integrity.NetworkKey(s.Secret, addr), UserAgentFamily: integrity.UserAgentFamily(r.UserAgent()),
	}
	if ip, err := netip.ParseAddr(addr); err == nil {
		if info, ok := s.ASN.Lookup(ip); ok {
			signals.ASN, signals.HostingNetwork = info.ASN, info.Hosting
		}
	}
	return signals
}

func caseStatus(raw string) (integrity.CaseStatus, bool) {
	switch s := integrity.CaseStatus(raw); s {
	case "", integrity.CaseOpen, integrity.CaseConfirmed, integrity.CaseDismissed:
		return s, true
	}
	return "", false
}

// auditCases answers GET /v1/audit/campaigns/{id}/cases?status=: the review queue, read-only, without members.
func (h *handlers) auditCases(w http.ResponseWriter, r *http.Request) {
	campaignID, ok := h.auditor(w, r)
	if !ok {
		return
	}
	status, ok := caseStatus(r.URL.Query().Get("status"))
	if !ok {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "status must be OPEN, CONFIRMED or DISMISSED")
		return
	}
	cases, err := h.deps.Integrity.ListCases(r.Context(), campaignID, status)
	if err != nil {
		h.log.Error("list cases failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"campaign_id": campaignID, "cases": cases})
}

// listCases answers GET /internal/v1/integrity/campaigns/{campaignID}/cases?status=.
func (h *internalHandlers) listCases(w http.ResponseWriter, r *http.Request) {
	campaignID, err := uuid.Parse(r.PathValue("campaignID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign id must be a UUID")
		return
	}
	status, ok := caseStatus(r.URL.Query().Get("status"))
	if !ok {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "status must be OPEN, CONFIRMED or DISMISSED")
		return
	}
	cases, err := h.deps.Integrity.ListCases(r.Context(), campaignID, status)
	if err != nil {
		h.log.Error("list cases failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"campaign_id": campaignID, "cases": cases})
}

// scanCampaign answers POST /internal/v1/integrity/campaigns/{campaignID}/scan: run the detectors now.
func (h *internalHandlers) scanCampaign(w http.ResponseWriter, r *http.Request) {
	campaignID, err := uuid.Parse(r.PathValue("campaignID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign id must be a UUID")
		return
	}
	n, err := h.deps.Integrity.Scan(r.Context(), campaignID)
	if err != nil {
		h.log.Error("scan failed", "error", err, "campaign_id", campaignID)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"campaign_id": campaignID, "open_cases_touched": n})
}

// getCase answers GET /v1/integrity/cases/{caseID} to an administrator, members included.
func (h *handlers) getCase(w http.ResponseWriter, r *http.Request) {
	if _, ok := h.admin(w, r); !ok {
		return
	}
	caseID, err := uuid.Parse(r.PathValue("caseID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "case id must be a UUID")
		return
	}
	c, err := h.deps.Integrity.GetCase(r.Context(), caseID)
	h.writeCase(w, c, err)
}

type decisionRequest struct {
	Decision string `json:"decision"`
	Reason   string `json:"reason"`
}

// decideCase answers POST /v1/integrity/cases/{caseID}/decision {decision: CONFIRM|DISMISS, reason} to an
// administrator, whose token subject becomes the case's decided_by. CONFIRM invalidates every vote of the case's actors
// in the campaign. Repeating a decision that failed halfway is safe; a case already decided answers 409 with its
// current state.
func (h *handlers) decideCase(w http.ResponseWriter, r *http.Request) {
	by, ok := h.admin(w, r)
	if !ok {
		return
	}
	caseID, err := uuid.Parse(r.PathValue("caseID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "case id must be a UUID")
		return
	}
	var req decisionRequest
	if err := decodeJSON(w, r, 4<<10, &req); err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "malformed JSON body: "+err.Error())
		return
	}
	if req.Decision != "CONFIRM" && req.Decision != "DISMISS" {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "decision must be CONFIRM or DISMISS")
		return
	}
	c, err := h.deps.Integrity.Decide(r.Context(), caseID, integrity.Decision{
		Confirm: req.Decision == "CONFIRM", Reason: req.Reason, DecidedBy: by})
	h.writeCase(w, c, err)
}

func (h *handlers) writeCase(w http.ResponseWriter, c integrity.Case, err error) {
	switch {
	case err == nil:
		writeJSON(w, http.StatusOK, c)
	case errors.Is(err, integrity.ErrCaseNotFound):
		writeError(w, http.StatusNotFound, "CASE_NOT_FOUND", err.Error())
	case errors.Is(err, integrity.ErrCaseAlreadyDecided):
		writeJSON(w, http.StatusConflict, map[string]any{
			"error": errorDetail{Code: "CASE_ALREADY_DECIDED", Message: err.Error()}, "case": c})
	case errors.Is(err, integrity.ErrInvalidDecision):
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", err.Error())
	default:
		h.log.Error("review case failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again; the decision is idempotent")
	}
}
