package httpapi

import (
	"errors"
	"net/http"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
)

// myQuota answers GET /v1/campaigns/{id}/me/quota: what the caller may still vote in this campaign, for the free and
// the paid allowance, and when the period resets. The actor is the token subject, like for voting.
func (h *handlers) myQuota(w http.ResponseWriter, r *http.Request) {
	who, ok := h.principal(w, r)
	if !ok {
		return
	}
	campaignID, err := uuid.Parse(r.PathValue("campaignID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign id must be a UUID")
		return
	}
	view, err := h.deps.Quota.ActorQuota(r.Context(), campaignID, who.Subject)
	switch {
	case errors.Is(err, voting.ErrCampaignNotFound):
		writeError(w, http.StatusNotFound, "CAMPAIGN_NOT_FOUND", err.Error())
	case err != nil:
		h.log.Error("quota view failed", "error", err, "campaign_id", campaignID)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
	default:
		// Advice only, like the rest of the view: the vote decides with the database clock.
		now := time.Now()
		oldEnough := view.MinAccountAge == 0 ||
			(!who.AccountCreatedAt.IsZero() && now.Sub(who.AccountCreatedAt) >= time.Duration(view.MinAccountAge)*time.Second)
		otpFresh := view.OtpMaxAge == 0 ||
			(!who.OtpVerifiedAt.IsZero() && !now.After(who.OtpVerifiedAt.Add(time.Duration(view.OtpMaxAge)*time.Second)))
		writeJSON(w, http.StatusOK, struct {
			voting.QuotaView
			IdentityAllowed bool `json:"identity_allowed"`
		}{view, who.Level.AtLeast(view.MinIdentity) && oldEnough && otpFresh})
	}
}
