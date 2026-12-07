package voting

import (
	"fmt"
	"time"

	"github.com/google/uuid"
)

// Scope keys name one quota counter of one actor. Voting and the read-only quota view build them with the
// same functions, so the view can never read a counter the vote does not write.

// FreeCampaignScopeKey is the counter of an actor's free votes in a campaign.
func FreeCampaignScopeKey(campaignID uuid.UUID, actorID string) string {
	return fmt.Sprintf("%s:%s:%s", ScopeFreeActorCampaign, campaignID, actorID)
}

// FreeCandidateScopeKey is the counter of an actor's free votes for one candidate.
func FreeCandidateScopeKey(campaignID, candidateID uuid.UUID, actorID string) string {
	return fmt.Sprintf("%s:%s:%s:%s", ScopeFreeActorCandidate, campaignID, candidateID, actorID)
}

// PaidCampaignScopeKey is the counter of an actor's paid votes in a campaign.
func PaidCampaignScopeKey(campaignID uuid.UUID, actorID string) string {
	return fmt.Sprintf("%s:%s:%s", ScopePaidActorCampaign, campaignID, actorID)
}

// QuotaPeriodEnd is when the period that starts at start ends: the campaign end, or the next local midnight.
func QuotaPeriodEnd(campaign CampaignSnapshot, start time.Time) (time.Time, error) {
	switch campaign.Rules.QuotaPeriod {
	case QuotaPeriodCampaign:
		return campaign.EndsAt, nil
	case QuotaPeriodDay:
		loc, err := time.LoadLocation(campaign.Timezone)
		if err != nil {
			return time.Time{}, fmt.Errorf("campaign %s timezone: %w", campaign.CampaignID, err)
		}
		local := start.In(loc)
		return time.Date(local.Year(), local.Month(), local.Day()+1, 0, 0, 0, 0, loc), nil
	}
	return time.Time{}, fmt.Errorf("campaign %s: unknown quota period %q", campaign.CampaignID, campaign.Rules.QuotaPeriod)
}

// QuotaBudget is one allowance and how much of it an actor has used in the current period.
type QuotaBudget struct {
	Limit     int `json:"limit"`
	Used      int `json:"used"`
	Remaining int `json:"remaining"`
}

// CandidateQuota is the free votes an actor has used for one candidate.
type CandidateQuota struct {
	CandidateID uuid.UUID `json:"candidate_id"`
	Used        int       `json:"used"`
	Remaining   int       `json:"remaining"`
}

// FreeQuota is the free allowance: the campaign-wide budget and, if the rules set one, the per-candidate cap.
type FreeQuota struct {
	QuotaBudget
	PerCandidateLimit *int             `json:"per_candidate_limit,omitempty"`
	Candidates        []CandidateQuota `json:"candidates,omitempty"`
}

// PaidQuota is the paid allowance. Limit and Remaining are nil when the rules do not cap paid votes. Paid votes never
// use the free allowance (separate budgets).
type PaidQuota struct {
	Price     int  `json:"price"`
	Points    int  `json:"points_per_vote"`
	Limit     *int `json:"limit"`
	Used      int  `json:"used"`
	Remaining *int `json:"remaining"`
}

// QuotaView is what an actor may still do in a campaign right now. It is advice, not a reservation: a vote can still be
// rejected with QUOTA_EXCEEDED if another request of the actor wins, and counters never go down when a vote is
// invalidated.
type QuotaView struct {
	CampaignID         uuid.UUID      `json:"campaign_id"`
	Status             CampaignStatus `json:"status"`
	AcceptingVotes     bool           `json:"accepting_votes"`
	Blocked            bool           `json:"blocked"` // a fraud review barred the actor from this campaign
	MinIdentity        IdentityLevel  `json:"min_identity"`
	MinAccountAge      int            `json:"min_account_age_seconds,omitempty"`
	OtpMaxAge          int            `json:"otp_max_age_seconds,omitempty"`
	QuotaPeriod        QuotaPeriod    `json:"quota_period"`
	PeriodStart        time.Time      `json:"period_start"`
	ResetsAt           time.Time      `json:"resets_at"`
	MaxVotesPerRequest int            `json:"max_votes_per_request"`
	Free               FreeQuota      `json:"free"`
	Paid               *PaidQuota     `json:"paid,omitempty"`
}

// QuotaScopeKeys lists the counters QuotaView reads for an actor.
func (c CampaignSnapshot) QuotaScopeKeys(actorID string, candidates []CandidateSnapshot) []string {
	keys := []string{FreeCampaignScopeKey(c.CampaignID, actorID), PaidCampaignScopeKey(c.CampaignID, actorID)}
	if c.Rules.FreeVotesPerCandidatePerPeriod != nil {
		for _, cand := range candidates {
			keys = append(keys, FreeCandidateScopeKey(c.CampaignID, cand.CandidateID, actorID))
		}
	}
	return keys
}

// QuotaView computes the view at instant now (the database time) from the counters of the current period, keyed by
// scope key; a counter that does not exist yet has been used zero times.
func (c CampaignSnapshot) QuotaView(actorID string, candidates []CandidateSnapshot, usage map[string]int, now time.Time) (QuotaView, error) {
	start, err := QuotaPeriodStart(c, now)
	if err != nil {
		return QuotaView{}, err
	}
	end, err := QuotaPeriodEnd(c, start)
	if err != nil {
		return QuotaView{}, err
	}
	rules := c.Rules
	budget := func(limit, used int) QuotaBudget {
		return QuotaBudget{Limit: limit, Used: used, Remaining: max(limit-used, 0)}
	}

	v := QuotaView{
		CampaignID: c.CampaignID, Status: c.Status, AcceptingVotes: c.AcceptsVotesAt(now),
		MinIdentity: rules.EffectiveMinIdentity(), MinAccountAge: rules.MinAccountAgeSeconds, OtpMaxAge: rules.OtpMaxAgeSeconds,
		QuotaPeriod: rules.QuotaPeriod, PeriodStart: start, ResetsAt: end, MaxVotesPerRequest: rules.MaxVotesPerRequest,
		Free: FreeQuota{QuotaBudget: budget(rules.FreeVotesPerPeriod, usage[FreeCampaignScopeKey(c.CampaignID, actorID)])},
	}
	if limit := rules.FreeVotesPerCandidatePerPeriod; limit != nil {
		v.Free.PerCandidateLimit = limit
		for _, cand := range candidates {
			if cand.Status != CandidateActive {
				continue
			}
			b := budget(*limit, usage[FreeCandidateScopeKey(c.CampaignID, cand.CandidateID, actorID)])
			v.Free.Candidates = append(v.Free.Candidates, CandidateQuota{CandidateID: cand.CandidateID, Used: b.Used, Remaining: b.Remaining})
		}
	}
	if rules.PaidVotingEnabled() {
		paid := &PaidQuota{Price: rules.PaidVotePrice, Points: rules.PaidVotePoints, Used: usage[PaidCampaignScopeKey(c.CampaignID, actorID)]}
		if limit := rules.PaidVotesPerPeriod; limit != nil {
			b := budget(*limit, paid.Used)
			paid.Limit, paid.Remaining = &b.Limit, &b.Remaining
		}
		v.Paid = paid
	}
	return v, nil
}
