// Package events defines the wire contracts of Voting Core domain events
// (contracts/events/*.schema.json).
package events

import (
	"encoding/json"
	"time"

	"github.com/google/uuid"
)

// Event types published by Voting Core.
const (
	TypeVoteAccepted           = "voting.VoteAccepted"
	TypeCreditReleaseRequested = "voting.CreditReleaseRequested"
	TypeVoteInvalidated        = "voting.VoteInvalidated"
	TypeFinalTallyComputed     = "voting.FinalTallyComputed"
	TypeVoteSignalsRecorded    = "voting.VoteSignalsRecorded"
	TypeReviewCleared          = "voting.ReviewCleared"

	TypeCampaignSnapshotPublished = "campaign.CampaignSnapshotPublished"
	TypeFinalizationRequested     = "campaign.FinalizationRequested"
)

// Kafka header names set on every published record.
const (
	HeaderEventID   = "event_id"
	HeaderEventType = "event_type"
)

// Envelope wraps every event published to Kafka (contracts/events/envelope.schema.json).
type Envelope struct {
	EventID       uuid.UUID       `json:"event_id"`
	EventType     string          `json:"event_type"`
	SchemaVersion int             `json:"schema_version"`
	AggregateID   string          `json:"aggregate_id"`
	OccurredAt    time.Time       `json:"occurred_at"`
	TraceID       string          `json:"trace_id,omitempty"`
	Payload       json.RawMessage `json:"payload"`
}

// VoteAcceptedV1 is the payload of voting.VoteAccepted, schema version 1.
// Partition key: candidate_id. Consumers deduplicate on LedgerEntryID, the identity of the
// underlying fact, so re-published events can never be counted twice.
type VoteAcceptedV1 struct {
	VoteID                  uuid.UUID `json:"vote_id"`
	CampaignID              uuid.UUID `json:"campaign_id"`
	CandidateID             uuid.UUID `json:"candidate_id"`
	ActorID                 string    `json:"actor_id"`
	VoteType                string    `json:"vote_type"`
	VoteCount               int       `json:"vote_count"`
	Points                  int       `json:"points"`
	AcceptedAt              time.Time `json:"accepted_at"`
	LedgerEntryID           int64     `json:"ledger_entry_id"`
	CampaignSnapshotVersion int64     `json:"campaign_snapshot_version"`
	RuleSetVersion          int       `json:"rule_set_version"`
	// Set for paid votes: credit-service captures the reservation on this event.
	AttemptID     *uuid.UUID `json:"attempt_id,omitempty"`
	ReservationID *uuid.UUID `json:"reservation_id,omitempty"`
	CreditAmount  int64      `json:"credit_amount,omitempty"`
}

// CreditReleaseRequestedV1 asks credit-service to release the reservation of a paid vote
// attempt that can never be accepted. Partition key: reservation_key.
type CreditReleaseRequestedV1 struct {
	ReservationKey uuid.UUID  `json:"reservation_key"` // = attempt_id
	ReservationID  *uuid.UUID `json:"reservation_id,omitempty"`
	AccountID      string     `json:"account_id"`
	Reason         string     `json:"reason"`
}

// VoteInvalidatedV1 corrects an accepted vote with a compensating (negative) ledger entry.
// Partition key: candidate_id.
type VoteInvalidatedV1 struct {
	VoteID        uuid.UUID `json:"vote_id"`
	CampaignID    uuid.UUID `json:"campaign_id"`
	CandidateID   uuid.UUID `json:"candidate_id"`
	LedgerEntryID int64     `json:"ledger_entry_id"`
	PointsDelta   int       `json:"points_delta"` // negative
	VoteCount     int       `json:"vote_count"`   // votes removed
	Reason        string    `json:"reason"`
	InvalidatedAt time.Time `json:"invalidated_at"`
}

// FinalizationRequestedV1 is published by campaign-service once the closing barrier passed.
type FinalizationRequestedV1 struct {
	CampaignID      uuid.UUID `json:"campaign_id"`
	EndsAt          time.Time `json:"ends_at"`
	SnapshotVersion int64     `json:"snapshot_version"`
}

// FinalStanding is one row of a final tally.
type FinalStanding struct {
	Rank        int64     `json:"rank"`
	CandidateID uuid.UUID `json:"candidate_id"`
	Points      int64     `json:"points"`
	VoteCount   int64     `json:"vote_count"`
}

// FinalTallyComputedV1 announces a new final tally version. Partition key: campaign_id.
type FinalTallyComputedV1 struct {
	CampaignID      uuid.UUID       `json:"campaign_id"`
	TallyVersion    int             `json:"tally_version"`
	Checksum        string          `json:"checksum"`
	LedgerWatermark int64           `json:"ledger_watermark"`
	EntryCount      int64           `json:"entry_count"`
	Reason          string          `json:"reason"`
	ComputedAt      time.Time       `json:"computed_at"`
	Standings       []FinalStanding `json:"standings"`
}

// ReviewClearedV1 announces that the integrity review of a final tally version is complete, so campaign-service may
// certify it. Published on the tally topic, partition key campaign_id, so it never overtakes the tally it clears.
type ReviewClearedV1 struct {
	CampaignID   uuid.UUID `json:"campaign_id"`
	TallyVersion int       `json:"tally_version"`
	ClearedAt    time.Time `json:"cleared_at"`
}

// VoteSignalsRecordedV1 is the payload of voting.VoteSignalsRecorded, schema version 1: where an accepted
// vote came from, coarsely and pseudonymously, for fraud review. Written in the vote's transaction; topic
// votee.voting.vote-signals.v1, partition key campaign_id. Consumers deduplicate on VoteID.
type VoteSignalsRecordedV1 struct {
	VoteID           uuid.UUID  `json:"vote_id"`
	CampaignID       uuid.UUID  `json:"campaign_id"`
	CandidateID      uuid.UUID  `json:"candidate_id"`
	ActorID          string     `json:"actor_id"`
	ActorType        string     `json:"actor_type"`
	AccountCreatedAt *time.Time `json:"account_created_at,omitempty"`
	VoteType         string     `json:"vote_type"`
	VoteCount        int        `json:"vote_count"`
	Points           int        `json:"points"`
	AcceptedAt       time.Time  `json:"accepted_at"`
	NetworkKey       string     `json:"network_key,omitempty"`
	UserAgentFamily  string     `json:"user_agent_family"`
	ASN              uint32     `json:"asn,omitempty"` // absent without an ASN database
	HostingNetwork   bool       `json:"hosting_network,omitempty"`
}
