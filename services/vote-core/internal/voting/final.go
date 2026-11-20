package voting

import (
	"errors"
	"time"

	"github.com/google/uuid"
)

// Finalization errors. ErrNotCaughtUp and ErrBarrierNotPassed are transient: the finalizer
// retries until Voting Core's campaign snapshot is current and the closing barrier has passed.
var (
	ErrNoFinalTally      = errors.New("no final tally")
	ErrNotCaughtUp       = errors.New("campaign snapshot is older than the finalization request")
	ErrBarrierNotPassed  = errors.New("closing barrier has not passed yet")
	ErrCampaignNotClosed = errors.New("campaign is not closed")
	ErrVoteNotFound      = errors.New("vote not found")
)

// FinalStanding is one candidate's final position.
type FinalStanding struct {
	Rank        int64     `json:"rank"`
	CandidateID uuid.UUID `json:"candidate_id"`
	Points      int64     `json:"points"`
	VoteCount   int64     `json:"vote_count"`
}

// FinalTally is one immutable version of a campaign's final ranking.
type FinalTally struct {
	CampaignID      uuid.UUID       `json:"campaign_id"`
	TallyVersion    int             `json:"tally_version"`
	LedgerWatermark int64           `json:"ledger_watermark"`
	EntryCount      int64           `json:"entry_count"`
	Checksum        string          `json:"checksum"`
	Reason          string          `json:"reason"`
	ComputedAt      time.Time       `json:"computed_at"`
	Standings       []FinalStanding `json:"standings"`
}

// Invalidation is the result of correcting a vote.
type Invalidation struct {
	VoteID        uuid.UUID   `json:"vote_id"`
	LedgerEntryID int64       `json:"ledger_entry_id"`
	PointsDelta   int         `json:"points_delta"`
	AlreadyDone   bool        `json:"already_invalidated"`
	NewTally      *FinalTally `json:"new_final_tally,omitempty"`
}
