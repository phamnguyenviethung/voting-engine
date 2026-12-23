package httpapi

import (
	"net/http"
	"strconv"

	"github.com/google/uuid"
)

const (
	defaultAuditLimit = 100
	maxAuditLimit     = 1000
)

// canAudit reports whether the request carries a valid token of an auditor or administrator. A missing or invalid
// token is not an error here: the caller is then simply the public.
func (h *handlers) canAudit(r *http.Request) bool {
	token, ok := bearerToken(r)
	if !ok || h.deps.Auth == nil {
		return false
	}
	p, err := h.deps.Auth.Verify(r.Context(), token)
	return err == nil && p.CanAudit()
}

// auditor answers 401 or 403 itself unless the caller is an AUDITOR or ADMIN.
func (h *handlers) auditor(w http.ResponseWriter, r *http.Request) (uuid.UUID, bool) {
	who, ok := h.principal(w, r)
	if !ok {
		return uuid.Nil, false
	}
	if !who.CanAudit() {
		writeError(w, http.StatusForbidden, "AUDITOR_REQUIRED", "the AUDITOR or ADMIN role is required")
		return uuid.Nil, false
	}
	campaignID, err := uuid.Parse(r.PathValue("campaignID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign id must be a UUID")
		return uuid.Nil, false
	}
	return campaignID, true
}

// admin answers 401 or 403 itself unless the caller is an ADMIN. The subject it returns is recorded with what they change.
func (h *handlers) admin(w http.ResponseWriter, r *http.Request) (subject string, ok bool) {
	who, ok := h.principal(w, r)
	if !ok {
		return "", false
	}
	if !who.IsAdmin() {
		writeError(w, http.StatusForbidden, "ADMIN_REQUIRED", "the ADMIN role is required")
		return "", false
	}
	return who.Subject, true
}

// auditTallies answers GET /v1/audit/campaigns/{id}/tallies: every final tally version with its watermark, checksum and
// reason, so an auditor can follow each correction.
func (h *handlers) auditTallies(w http.ResponseWriter, r *http.Request) {
	campaignID, ok := h.auditor(w, r)
	if !ok {
		return
	}
	versions, err := h.deps.Audit.TallyVersions(r.Context(), campaignID)
	if err != nil {
		h.log.Error("tally versions failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"campaign_id": campaignID, "versions": versions})
}

// auditInvalidations answers GET /v1/audit/campaigns/{id}/invalidations?after=<ledger_entry_id>&limit=<n>.
func (h *handlers) auditInvalidations(w http.ResponseWriter, r *http.Request) {
	campaignID, ok := h.auditor(w, r)
	if !ok {
		return
	}
	after := int64(0)
	if raw := r.URL.Query().Get("after"); raw != "" {
		n, err := strconv.ParseInt(raw, 10, 64)
		if err != nil || n < 0 {
			writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "after must be a ledger entry id")
			return
		}
		after = n
	}
	limit := defaultAuditLimit
	if raw := r.URL.Query().Get("limit"); raw != "" {
		n, err := strconv.Atoi(raw)
		if err != nil || n < 1 || n > maxAuditLimit {
			writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "limit must be between 1 and "+strconv.Itoa(maxAuditLimit))
			return
		}
		limit = n
	}
	items, err := h.deps.Audit.Invalidations(r.Context(), campaignID, after, limit)
	if err != nil {
		h.log.Error("invalidations failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	body := map[string]any{"campaign_id": campaignID, "invalidations": items}
	if len(items) == limit {
		body["next_after"] = items[len(items)-1].LedgerEntryID
	}
	writeJSON(w, http.StatusOK, body)
}
