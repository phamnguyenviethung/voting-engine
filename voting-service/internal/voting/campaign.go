package voting

import (
	"errors"
	"fmt"
	"time"
	_ "time/tzdata" // campaign timezones must resolve regardless of the host's tz database

	"github.com/google/uuid"
)

// CampaignStatus mirrors the lifecycle owned by campaign-service.
type CampaignStatus string

const (
	CampaignDraft      CampaignStatus = "DRAFT"
	CampaignScheduled  CampaignStatus = "SCHEDULED"
	CampaignActive     CampaignStatus = "ACTIVE"
	CampaignPaused     CampaignStatus = "PAUSED"
	CampaignEnded      CampaignStatus = "ENDED"
	CampaignFinalizing CampaignStatus = "FINALIZING"
	CampaignFinalized  CampaignStatus = "FINALIZED"
	CampaignCertified  CampaignStatus = "CERTIFIED" // the review period has passed: the result is official
	CampaignCancelled  CampaignStatus = "CANCELLED"
)

func (s CampaignStatus) valid() bool {
	switch s {
	case CampaignDraft, CampaignScheduled, CampaignActive, CampaignPaused, CampaignEnded,
		CampaignFinalizing, CampaignFinalized, CampaignCertified, CampaignCancelled:
		return true
	}
	return false
}

// CandidateStatus is the eligibility of a candidate within a campaign.
type CandidateStatus string

const (
	CandidateActive    CandidateStatus = "ACTIVE"
	CandidateWithdrawn CandidateStatus = "WITHDRAWN"
)

// QuotaPeriod defines how free vote quotas reset.
type QuotaPeriod string

const (
	// QuotaPeriodDay resets at midnight in the campaign timezone.
	QuotaPeriodDay QuotaPeriod = "DAY"
	// QuotaPeriodCampaign never resets during the campaign.
	QuotaPeriodCampaign QuotaPeriod = "CAMPAIGN"
)

// IdentityLevel is how well an actor is known. Levels are ordered: a higher level
// satisfies a lower requirement.
type IdentityLevel string

const (
	IdentityAccount         IdentityLevel = "ACCOUNT"
	IdentityVerifiedAccount IdentityLevel = "VERIFIED_ACCOUNT"
)

func (l IdentityLevel) rank() int {
	switch l {
	case IdentityAccount:
		return 1
	case IdentityVerifiedAccount:
		return 2
	default:
		return 0
	}
}

// Valid reports whether l is a supported identity level.
func (l IdentityLevel) Valid() bool {
	return l == IdentityAccount || l == IdentityVerifiedAccount
}

// AtLeast reports whether l satisfies the requirement.
func (l IdentityLevel) AtLeast(required IdentityLevel) bool { return l.rank() >= required.rank() }

// Rules is the versioned rule set attached to a campaign.
type Rules struct {
	FreeVotesPerPeriod             int         `json:"free_votes_per_period"`
	FreeVotesPerCandidatePerPeriod *int        `json:"free_votes_per_candidate_per_period,omitempty"`
	QuotaPeriod                    QuotaPeriod `json:"quota_period"`
	MaxVotesPerRequest             int         `json:"max_votes_per_request"`
	FreeVotePoints                 int         `json:"free_vote_points"`
	// PaidVotePrice is the credit cost of one paid vote; 0 disables paid voting.
	PaidVotePrice int `json:"paid_vote_price,omitempty"`
	// PaidVotePoints is the weight of one paid vote.
	PaidVotePoints int `json:"paid_vote_points,omitempty"`
	// PaidVotesPerPeriod caps purchased votes per actor (anti-whale); nil means no cap.
	PaidVotesPerPeriod *int `json:"paid_votes_per_period,omitempty"`
	// MinIdentity is the weakest identity allowed to vote (the campaign access policy). Unset means ACCOUNT.
	MinIdentity IdentityLevel `json:"min_identity,omitempty"`
	// MinAccountAgeSeconds is how old an account must be to vote (0: no minimum), against accounts created in bulk
	// just before the end.
	MinAccountAgeSeconds int `json:"min_account_age_seconds,omitempty"`
	// RankingFreezeSeconds freezes the public live ranking that long before EndsAt (0: never). Votes are still
	// accepted and counted; only what the public sees stops changing until the final tally.
	RankingFreezeSeconds int `json:"ranking_freeze_seconds,omitempty"`
	// ReviewPeriodSeconds keeps the final result provisional that long after the first final tally, so fraud can be
	// reviewed and invalidated before it is official (0: the first final tally is official).
	ReviewPeriodSeconds int `json:"review_period_seconds,omitempty"`
	// OtpMaxAgeSeconds requires a recent email OTP verification within that many seconds before casting a vote
	// (0: no step-up email OTP required by the campaign).
	OtpMaxAgeSeconds int `json:"otp_max_age_seconds,omitempty"`
}

// Limits of the account age, ranking freeze, review period and step-up OTP rules, identical in campaign-service.
const (
	MaxMinAccountAgeSeconds = 31_536_000 // one year
	MaxRankingFreezeSeconds = 2_592_000  // thirty days
	MaxReviewPeriodSeconds  = 2_592_000  // thirty days
	MaxOtpMaxAgeSeconds     = 2_592_000  // thirty days
)

// EffectiveMinIdentity is the access policy with the default applied.
func (r Rules) EffectiveMinIdentity() IdentityLevel {
	if r.MinIdentity == IdentityVerifiedAccount {
		return IdentityVerifiedAccount
	}
	return IdentityAccount
}

// PaidVotingEnabled reports whether the rule set allows paid votes.
func (r Rules) PaidVotingEnabled() bool { return r.PaidVotePrice > 0 }

// Validate checks rule set consistency.
func (r Rules) Validate() error {
	var errs []error
	if r.FreeVotesPerPeriod < 0 {
		errs = append(errs, errors.New("free_votes_per_period must be >= 0"))
	}
	if r.FreeVotesPerCandidatePerPeriod != nil && *r.FreeVotesPerCandidatePerPeriod < 0 {
		errs = append(errs, errors.New("free_votes_per_candidate_per_period must be >= 0"))
	}
	if r.QuotaPeriod != QuotaPeriodDay && r.QuotaPeriod != QuotaPeriodCampaign {
		errs = append(errs, fmt.Errorf("quota_period must be %q or %q", QuotaPeriodDay, QuotaPeriodCampaign))
	}
	if r.MaxVotesPerRequest < 1 || r.MaxVotesPerRequest > MaxVoteCount {
		errs = append(errs, fmt.Errorf("max_votes_per_request must be between 1 and %d", MaxVoteCount))
	}
	if r.FreeVotePoints < 1 || r.FreeVotePoints > 1000 {
		errs = append(errs, errors.New("free_vote_points must be between 1 and 1000"))
	}
	if r.PaidVotePrice < 0 || r.PaidVotePrice > 1_000_000 {
		errs = append(errs, errors.New("paid_vote_price must be between 0 and 1000000"))
	}
	if r.PaidVotingEnabled() && (r.PaidVotePoints < 1 || r.PaidVotePoints > 1000) {
		errs = append(errs, errors.New("paid_vote_points must be between 1 and 1000 when paid voting is enabled"))
	}
	if r.PaidVotesPerPeriod != nil && *r.PaidVotesPerPeriod < 0 {
		errs = append(errs, errors.New("paid_votes_per_period must be >= 0"))
	}
	if r.MinIdentity != "" && !r.MinIdentity.Valid() {
		errs = append(errs, fmt.Errorf("min_identity must be %q or %q", IdentityAccount, IdentityVerifiedAccount))
	}
	if r.MinAccountAgeSeconds < 0 || r.MinAccountAgeSeconds > MaxMinAccountAgeSeconds {
		errs = append(errs, fmt.Errorf("min_account_age_seconds must be between 0 and %d", MaxMinAccountAgeSeconds))
	}
	if r.RankingFreezeSeconds < 0 || r.RankingFreezeSeconds > MaxRankingFreezeSeconds {
		errs = append(errs, fmt.Errorf("ranking_freeze_seconds must be between 0 and %d", MaxRankingFreezeSeconds))
	}
	if r.ReviewPeriodSeconds < 0 || r.ReviewPeriodSeconds > MaxReviewPeriodSeconds {
		errs = append(errs, fmt.Errorf("review_period_seconds must be between 0 and %d", MaxReviewPeriodSeconds))
	}
	if r.OtpMaxAgeSeconds < 0 || r.OtpMaxAgeSeconds > MaxOtpMaxAgeSeconds {
		errs = append(errs, fmt.Errorf("otp_max_age_seconds must be between 0 and %d", MaxOtpMaxAgeSeconds))
	}
	return errors.Join(errs...)
}

// CandidateSnapshot is a candidate as replicated from campaign-service.
type CandidateSnapshot struct {
	CandidateID uuid.UUID       `json:"candidate_id"`
	Name        string          `json:"name,omitempty"`
	Status      CandidateStatus `json:"status"`
}

// CampaignNames is what a ranking shows besides points, as the last snapshot carried it: the display names of a campaign
// and its candidates, and which candidates have withdrawn and are not ranked. A name that the snapshot did not carry is
// absent.
type CampaignNames struct {
	Name       string
	Candidates map[uuid.UUID]string
	Withdrawn  []uuid.UUID
}

// CampaignSnapshot is Voting Core's read model of a campaign.
type CampaignSnapshot struct {
	CampaignID      uuid.UUID           `json:"campaign_id"`
	Name            string              `json:"name,omitempty"`
	Status          CampaignStatus      `json:"status"`
	StartsAt        time.Time           `json:"starts_at"`
	EndsAt          time.Time           `json:"ends_at"`
	Timezone        string              `json:"timezone"`
	SnapshotVersion int64               `json:"snapshot_version"`
	RuleSetVersion  int                 `json:"rule_set_version"`
	Rules           Rules               `json:"rules"`
	Candidates      []CandidateSnapshot `json:"candidates"`
}

// Validate checks snapshot consistency before it is applied.
func (c CampaignSnapshot) Validate() error {
	var errs []error
	if c.CampaignID == uuid.Nil {
		errs = append(errs, errors.New("campaign_id is required"))
	}
	if !c.Status.valid() {
		errs = append(errs, fmt.Errorf("unknown status %q", c.Status))
	}
	if !c.EndsAt.After(c.StartsAt) {
		errs = append(errs, errors.New("ends_at must be after starts_at"))
	}
	if !validTimezone(c.Timezone) {
		errs = append(errs, fmt.Errorf("invalid timezone %q", c.Timezone))
	}
	if c.SnapshotVersion < 1 {
		errs = append(errs, errors.New("snapshot_version must be >= 1"))
	}
	if c.RuleSetVersion < 1 {
		errs = append(errs, errors.New("rule_set_version must be >= 1"))
	}
	if err := c.Rules.Validate(); err != nil {
		errs = append(errs, fmt.Errorf("rules: %w", err))
	}
	seen := make(map[uuid.UUID]bool, len(c.Candidates))
	for _, cand := range c.Candidates {
		if cand.CandidateID == uuid.Nil {
			errs = append(errs, errors.New("candidate_id is required"))
		}
		if seen[cand.CandidateID] {
			errs = append(errs, fmt.Errorf("duplicate candidate %s", cand.CandidateID))
		}
		seen[cand.CandidateID] = true
		if cand.Status != CandidateActive && cand.Status != CandidateWithdrawn {
			errs = append(errs, fmt.Errorf("candidate %s: unknown status %q", cand.CandidateID, cand.Status))
		}
	}
	return errors.Join(errs...)
}

// validTimezone reports whether tz names an IANA time zone. "" and "Local" load too, but mean this host's zone.
// contracts/rules/timezone-validation.json holds the cases both services must agree on.
func validTimezone(tz string) bool {
	if tz == "" || tz == "Local" {
		return false
	}
	_, err := time.LoadLocation(tz)
	return err == nil
}

// ResultOfficial reports whether a final tally of the campaign, once one exists, is official: always without a
// review period, and from CERTIFIED with one. It does not wait for FINALIZED: the tally is computed in Voting Core
// while its snapshot still says FINALIZING, and campaign-service's FINALIZED reaches the snapshot only later. Before
// that the public sees neither the final tally nor, during a freeze, the live ranking.
func (c CampaignSnapshot) ResultOfficial() bool {
	switch c.Status {
	case CampaignCertified:
		return true
	case CampaignFinalizing, CampaignFinalized:
		return c.Rules.ReviewPeriodSeconds == 0
	}
	return false
}

// RankingFreezeAt is when the public live ranking stops changing, and whether the campaign freezes it at all.
func (c CampaignSnapshot) RankingFreezeAt() (time.Time, bool) {
	if c.Rules.RankingFreezeSeconds <= 0 {
		return time.Time{}, false
	}
	return c.EndsAt.Add(-time.Duration(c.Rules.RankingFreezeSeconds) * time.Second), true
}

// AcceptsVotesAt reports whether the campaign accepts votes at instant now.
// The window is [StartsAt, EndsAt). SCHEDULED is accepted so that a delayed lifecycle
// transition never blocks a vote inside the window.
func (c CampaignSnapshot) AcceptsVotesAt(now time.Time) bool {
	if c.Status != CampaignScheduled && c.Status != CampaignActive {
		return false
	}
	return !now.Before(c.StartsAt) && now.Before(c.EndsAt)
}
