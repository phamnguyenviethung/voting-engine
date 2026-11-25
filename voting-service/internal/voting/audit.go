package voting

import (
	"errors"
	"time"

	"github.com/google/uuid"
)

// FreezeBarrier is how long after the freeze instant the frozen ranking is computed. It exceeds the vote transaction
// timeout (5 s), so every vote accepted before the freeze has committed by then: the same closing barrier that
// finalization waits for at ends_at (ADR-0005, ADR-0016).
const FreezeBarrier = 10 * time.Second

// Frozen ranking outcomes. ErrRankingNotFrozen means the live ranking is the public one right now.
var (
	ErrRankingNotFrozen = errors.New("the ranking is not frozen")
	ErrFreezePending    = errors.New("the ranking is freezing; it is available after the closing barrier")
)

// FrozenRanking is the public ranking during the freeze: the ledger as it stood at FrozenAt.
type FrozenRanking struct {
	CampaignID uuid.UUID       `json:"campaign_id"`
	FrozenAt   time.Time       `json:"frozen_at"`
	ComputedAt time.Time       `json:"computed_at"`
	Standings  []FinalStanding `json:"standings"`
}

// TallyVersion is one version of a campaign's final tally without its standings: what an auditor compares.
type TallyVersion struct {
	TallyVersion    int       `json:"tally_version"`
	LedgerWatermark int64     `json:"ledger_watermark"`
	EntryCount      int64     `json:"entry_count"`
	Checksum        string    `json:"checksum"`
	Reason          string    `json:"reason"`
	ComputedAt      time.Time `json:"computed_at"`
}

// InvalidationRecord is one invalidated vote as the ledger records it. Reason is empty for invalidations recorded
// before the ledger kept reasons.
type InvalidationRecord struct {
	LedgerEntryID int64     `json:"ledger_entry_id"`
	VoteID        uuid.UUID `json:"vote_id"`
	CandidateID   uuid.UUID `json:"candidate_id"`
	PointsDelta   int       `json:"points_delta"`
	Reason        string    `json:"reason,omitempty"`
	InvalidatedAt time.Time `json:"invalidated_at"`
}

// Finalized reports whether a final tally has been published for a campaign in this status. From then on the final
// ranking is the answer and no ranking is frozen.
func (s CampaignStatus) Finalized() bool { return s == CampaignFinalized }
