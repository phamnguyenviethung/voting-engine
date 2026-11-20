package voting

import (
	"time"

	"github.com/google/uuid"
)

// HistoryCursor is a keyset position in an actor's vote history (newest first).
type HistoryCursor struct {
	AcceptedAt time.Time
	VoteID     uuid.UUID
}

// HistoryQuery selects an actor's votes, optionally within one campaign.
type HistoryQuery struct {
	ActorID    string
	CampaignID *uuid.UUID
	Limit      int
	After      *HistoryCursor
}

// VotePage is one page of vote history.
type VotePage struct {
	Votes []Vote
	Next  *HistoryCursor
}
