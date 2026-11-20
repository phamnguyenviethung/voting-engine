package httpapi

import (
	"errors"
	"net/http"
	"strconv"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/ranking"
	"github.com/votee/voting-service/internal/voting"
)

const (
	defaultRankingLimit = 20
	maxRankingLimit     = 200
)

type rankingResponse struct {
	CampaignID uuid.UUID          `json:"campaign_id"`
	Kind       string             `json:"kind"`
	Source     string             `json:"source"`
	Standings  []ranking.Standing `json:"standings"`
}

type finalRankingResponse struct {
	Kind string `json:"kind"`
	voting.FinalTally
}

// ranking serves ?kind=live (default, eventually consistent) or ?kind=final (latest
// immutable final tally version).
func (h *handlers) ranking(w http.ResponseWriter, r *http.Request) {
	campaignID, err := uuid.Parse(r.PathValue("campaignID"))
	if err != nil {
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "campaign id must be a UUID")
		return
	}
	switch r.URL.Query().Get("kind") {
	case "", "live":
		h.liveRanking(w, r, campaignID)
	case "final":
		h.finalRanking(w, r, campaignID)
	default:
		writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "kind must be live or final")
	}
}

func (h *handlers) liveRanking(w http.ResponseWriter, r *http.Request, campaignID uuid.UUID) {
	if h.deps.Ranking == nil {
		writeError(w, http.StatusNotFound, "NOT_FOUND", "live ranking not available")
		return
	}
	limit := defaultRankingLimit
	if raw := r.URL.Query().Get("limit"); raw != "" {
		n, err := strconv.Atoi(raw)
		if err != nil || n < 1 || n > maxRankingLimit {
			writeError(w, http.StatusBadRequest, "INVALID_REQUEST", "limit must be between 1 and "+strconv.Itoa(maxRankingLimit))
			return
		}
		limit = n
	}
	view, err := h.deps.Ranking.Live(r.Context(), campaignID, limit)
	if err != nil {
		h.log.Error("live ranking failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	if view.Standings == nil {
		view.Standings = []ranking.Standing{}
	}
	writeJSON(w, http.StatusOK, rankingResponse{CampaignID: campaignID, Kind: "LIVE", Source: view.Source, Standings: view.Standings})
}

func (h *handlers) finalRanking(w http.ResponseWriter, r *http.Request, campaignID uuid.UUID) {
	if h.deps.Final == nil {
		writeError(w, http.StatusNotFound, "NOT_FOUND", "final ranking not available")
		return
	}
	t, err := h.deps.Final.FinalTally(r.Context(), campaignID)
	switch {
	case errors.Is(err, voting.ErrNoFinalTally):
		writeError(w, http.StatusNotFound, "NOT_FINALIZED", "the campaign has no final tally yet")
	case err != nil:
		h.log.Error("final ranking failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
	default:
		writeJSON(w, http.StatusOK, finalRankingResponse{Kind: "FINAL", FinalTally: t})
	}
}
