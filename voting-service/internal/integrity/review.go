package integrity

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
)

// Rule names a detector. Each finding is a review case with a reason code, never an automatic invalidation: without
// labeled data no rule is precise enough to cancel votes on its own, and fan clubs that vote together look a lot
// like vote farms.
type Rule string

const (
	// RuleNetworkConcentration: many actors on one network voting almost only for one candidate.
	RuleNetworkConcentration Rule = "NETWORK_CONCENTRATION"
	// RuleRegularInterval: an actor whose votes arrive at near-constant intervals (a scheduled script).
	RuleRegularInterval Rule = "REGULAR_INTERVAL"
	// RuleNewAccountCohort: many accounts registered within minutes of each other that vote soon after and almost
	// only for one candidate.
	RuleNewAccountCohort Rule = "NEW_ACCOUNT_COHORT"
	// RuleCandidateShareSpike: a candidate's share of a 5-minute window far above its usual share (robust z-score on
	// shares, so a broadcast that lifts every candidate does not count). Informational: the case names no actors.
	RuleCandidateShareSpike Rule = "CANDIDATE_SHARE_SPIKE"
	// RuleHostingNetwork: several actors voting from one cloud or hosting provider's autonomous system.
	// People rarely vote from servers; VPN exits live there too, which is why a reviewer decides.
	RuleHostingNetwork Rule = "HOSTING_NETWORK"
)

// CaseStatus is the review state of a case. Only OPEN cases are updated by later scans.
type CaseStatus string

const (
	CaseOpen      CaseStatus = "OPEN"
	CaseConfirmed CaseStatus = "CONFIRMED"
	CaseDismissed CaseStatus = "DISMISSED"
)

// Case is one finding of a detector about one subject (a network, an actor, a cohort, a window).
type Case struct {
	CaseID         uuid.UUID       `json:"case_id"`
	CampaignID     uuid.UUID       `json:"campaign_id"`
	Rule           Rule            `json:"rule"`
	SubjectKey     string          `json:"subject_key"`
	Score          int             `json:"score"` // 0–100, orders the review queue; not a verdict
	Evidence       json.RawMessage `json:"evidence"`
	Members        []string        `json:"members,omitempty"` // actors whose votes a confirmation invalidates
	MemberCount    int             `json:"member_count"`
	Status         CaseStatus      `json:"status"`
	CreatedAt      time.Time       `json:"created_at"`
	UpdatedAt      time.Time       `json:"updated_at"`
	DecidedBy      string          `json:"decided_by,omitempty"`
	DecisionReason string          `json:"decision_reason,omitempty"`
	DecidedAt      *time.Time      `json:"decided_at,omitempty"`
	Invalidated    int             `json:"invalidated_votes,omitempty"`
}

// Errors of the review use cases.
var (
	ErrCaseNotFound       = errors.New("review case not found")
	ErrCaseAlreadyDecided = errors.New("review case already decided")
)

// Decision is an operator's verdict on a case.
type Decision struct {
	Confirm   bool
	Reason    string
	DecidedBy string
}

// CaseStore persists signals and cases and runs the detectors (adapter: integritystore).
type CaseStore interface {
	// Scan runs every detector over the campaign's signals and opens or refreshes cases; returns the open cases
	// touched. Decided cases are never changed by a scan.
	Scan(ctx context.Context, campaignID uuid.UUID, t Thresholds) (int, error)
	ListCases(ctx context.Context, campaignID uuid.UUID, status CaseStatus) ([]Case, error)
	// CountBlockingCases counts the open cases that name actors: the ones that keep a result from certification.
	CountBlockingCases(ctx context.Context, campaignID uuid.UUID) (int, error)
	// HasSignals reports whether the campaign has any signal for the detectors to judge by.
	HasSignals(ctx context.Context, campaignID uuid.UUID) (bool, error)
	// GetCase returns the case with its members; ErrCaseNotFound if absent.
	GetCase(ctx context.Context, caseID uuid.UUID) (Case, error)
	// CloseCase records the decision if the case is still OPEN; ErrCaseAlreadyDecided otherwise.
	CloseCase(ctx context.Context, caseID uuid.UUID, status CaseStatus, d Decision, invalidated int) (Case, error)
}

// Votes lists and invalidates votes and blocks actors. Implemented by Voting Core's store: invalidation stays its audited operation
// (append-only negative ledger entry, a new tally version once finalized; quota and credit are not returned).
type Votes interface {
	// BlockActors bars actors from voting further in the campaign, after waiting for their votes in flight.
	BlockActors(ctx context.Context, campaignID uuid.UUID, actorIDs []string, reason string) error
	ActorVoteIDs(ctx context.Context, campaignID uuid.UUID, actorIDs []string) ([]uuid.UUID, error)
	// InvalidateVotes invalidates votes of one campaign by one person with one reason and one corrected tally version per batch;
	// already invalidated votes are skipped. Returns how many were newly invalidated.
	InvalidateVotes(ctx context.Context, campaignID uuid.UUID, voteIDs []uuid.UUID, by, reason string) (int, error)
}

// Reviewer runs scans and carries out decisions on cases.
type Reviewer struct {
	cases      CaseStore
	votes      Votes
	thresholds Thresholds
}

// NewReviewer returns a Reviewer.
func NewReviewer(cases CaseStore, votes Votes, t Thresholds) *Reviewer {
	return &Reviewer{cases: cases, votes: votes, thresholds: t}
}

// Scan runs the detectors for one campaign now.
func (r *Reviewer) Scan(ctx context.Context, campaignID uuid.UUID) (int, error) {
	return r.cases.Scan(ctx, campaignID, r.thresholds)
}

// ListCases lists the cases of a campaign, highest score first; an empty status lists all.
func (r *Reviewer) ListCases(ctx context.Context, campaignID uuid.UUID, status CaseStatus) ([]Case, error) {
	return r.cases.ListCases(ctx, campaignID, status)
}

// GetCase returns one case with its members.
func (r *Reviewer) GetCase(ctx context.Context, caseID uuid.UUID) (Case, error) {
	return r.cases.GetCase(ctx, caseID)
}

// Decide confirms or dismisses an OPEN case. A confirmation bars the case's actors from the campaign and then
// invalidates every vote they cast in it, free and paid alike, with a reason that names the case. Both steps are
// idempotent and happen before the case is closed, so a decision that fails halfway leaves the case OPEN and can
// simply be repeated.
func (r *Reviewer) Decide(ctx context.Context, caseID uuid.UUID, d Decision) (Case, error) {
	if d.Reason == "" || d.DecidedBy == "" {
		return Case{}, fmt.Errorf("%w: reason and decided_by are required", ErrInvalidDecision)
	}
	c, err := r.cases.GetCase(ctx, caseID)
	if err != nil {
		return Case{}, err
	}
	if c.Status != CaseOpen {
		return c, ErrCaseAlreadyDecided
	}
	if !d.Confirm {
		return r.cases.CloseCase(ctx, caseID, CaseDismissed, d, 0)
	}
	invalidated := 0
	if len(c.Members) > 0 {
		reason := fmt.Sprintf("integrity case %s (%s) confirmed: %s", c.CaseID, c.Rule, d.Reason) // public with the corrected tally: names no one
		// Block first: the votes listed next are then all the actors will ever have.
		if err := r.votes.BlockActors(ctx, c.CampaignID, c.Members, reason); err != nil {
			return Case{}, err
		}
		ids, err := r.votes.ActorVoteIDs(ctx, c.CampaignID, c.Members)
		if err != nil {
			return Case{}, err
		}
		if invalidated, err = r.votes.InvalidateVotes(ctx, c.CampaignID, ids, d.DecidedBy, reason); err != nil {
			return Case{}, fmt.Errorf("invalidate votes: %w", err)
		}
	}
	return r.cases.CloseCase(ctx, caseID, CaseConfirmed, d, invalidated)
}

// ErrInvalidDecision means the decision request is incomplete.
var ErrInvalidDecision = errors.New("invalid decision")
