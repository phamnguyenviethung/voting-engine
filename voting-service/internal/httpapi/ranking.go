package httpapi

import (
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/ranking"
	"github.com/votee/voting-service/internal/voting"
)

const (
	defaultRankingLimit = 20
	maxRankingLimit     = 200
)

// liveStanding and finalStanding add the candidate name to a standing. The name is read from the campaign snapshot, not
// from the ranking projection, so a standing of a candidate whose name is unknown simply has none.
type liveStanding struct {
	ranking.Standing
	Name string `json:"name,omitempty"`
}

type finalStanding struct {
	voting.FinalStanding
	Name string `json:"name,omitempty"`
}

type rankingResponse struct {
	CampaignID   uuid.UUID      `json:"campaign_id"`
	CampaignName string         `json:"campaign_name,omitempty"`
	Kind         string         `json:"kind"`
	Source       string         `json:"source"`
	Standings    []liveStanding `json:"standings"`
}

// frozenRankingResponse is the public ranking during a freeze: kind FROZEN, as the ledger stood at frozen_at.
type frozenRankingResponse struct {
	CampaignID   uuid.UUID       `json:"campaign_id"`
	CampaignName string          `json:"campaign_name,omitempty"`
	Kind         string          `json:"kind"`
	FrozenAt     time.Time       `json:"frozen_at"`
	ComputedAt   time.Time       `json:"computed_at"`
	Standings    []finalStanding `json:"standings"`
}

type finalRankingResponse struct {
	Kind         string `json:"kind"`
	CampaignName string `json:"campaign_name,omitempty"`
	// Official is false while the campaign's review period runs; only auditors see such a result.
	Official bool `json:"official"`
	voting.FinalTally
	Standings []finalStanding `json:"standings"` // shadows FinalTally.Standings: same fields plus the name
}

// names returns the names of a campaign, or empty names when none can be read: a ranking without names is still a
// correct ranking, so a failure here is logged and never fails the request.
func (h *handlers) names(r *http.Request, campaignID uuid.UUID) voting.CampaignNames {
	if h.deps.Names == nil {
		return voting.CampaignNames{}
	}
	n, err := h.deps.Names.CampaignNames(r.Context(), campaignID)
	if err != nil && !errors.Is(err, voting.ErrCampaignNotFound) {
		h.log.Warn("campaign names unavailable", "error", err, "campaign_id", campaignID)
	}
	return n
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
	if h.deps.Frozen != nil && !h.canAudit(r) {
		frozen, err := h.deps.Frozen.FrozenRanking(r.Context(), campaignID, limit)
		switch {
		case err == nil:
			names := h.names(r, campaignID)
			standings := make([]finalStanding, 0, len(frozen.Standings))
			for _, s := range frozen.Standings {
				standings = append(standings, finalStanding{FinalStanding: s, Name: names.Candidates[s.CandidateID]})
			}
			writeJSON(w, http.StatusOK, frozenRankingResponse{CampaignID: campaignID, CampaignName: names.Name, Kind: "FROZEN",
				FrozenAt: frozen.FrozenAt, ComputedAt: frozen.ComputedAt, Standings: standings})
			return
		case errors.Is(err, voting.ErrFreezePending):
			w.Header().Set("Retry-After", strconv.Itoa(int(voting.FreezeBarrier/time.Second)))
			writeError(w, http.StatusServiceUnavailable, "RANKING_FREEZING", err.Error())
			return
		case !errors.Is(err, voting.ErrRankingNotFrozen):
			h.log.Error("frozen ranking failed", "error", err)
			writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
			return
		}
	}
	names := h.names(r, campaignID)
	view, err := h.deps.Ranking.Live(r.Context(), campaignID, limit, names.Withdrawn)
	if err != nil {
		h.log.Error("live ranking failed", "error", err)
		writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
		return
	}
	standings := make([]liveStanding, 0, len(view.Standings))
	for _, s := range view.Standings {
		standings = append(standings, liveStanding{Standing: s, Name: names.Candidates[s.CandidateID]})
	}
	writeJSON(w, http.StatusOK, rankingResponse{CampaignID: campaignID, CampaignName: names.Name, Kind: "LIVE", Source: view.Source, Standings: standings})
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
		official, err := h.deps.Final.ResultOfficial(r.Context(), campaignID)
		if err != nil {
			h.log.Error("result status failed", "error", err)
			writeError(w, http.StatusServiceUnavailable, "TEMPORARILY_UNAVAILABLE", "try again later")
			return
		}
		if !official && !h.canAudit(r) {
			writeError(w, http.StatusConflict, "RESULT_UNDER_REVIEW", "the final result is under review and not official yet")
			return
		}
		names := h.names(r, campaignID)
		standings := make([]finalStanding, 0, len(t.Standings))
		for _, s := range t.Standings {
			standings = append(standings, finalStanding{FinalStanding: s, Name: names.Candidates[s.CandidateID]})
		}
		writeJSON(w, http.StatusOK, finalRankingResponse{Kind: "FINAL", CampaignName: names.Name, Official: official, FinalTally: t, Standings: standings})
	}
}
