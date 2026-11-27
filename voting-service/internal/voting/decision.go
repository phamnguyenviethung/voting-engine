package voting

import (
	"fmt"
	"sort"
	"time"
)

// QuotaScope names a quota counter type.
type QuotaScope string

const (
	ScopeFreeActorCampaign  QuotaScope = "FREE_ACTOR_CAMPAIGN"
	ScopeFreeActorCandidate QuotaScope = "FREE_ACTOR_CANDIDATE"
	ScopePaidActorCampaign  QuotaScope = "PAID_ACTOR_CAMPAIGN"
)

// QuotaClaim is an amount to consume from one quota counter.
type QuotaClaim struct {
	Scope       QuotaScope
	ScopeKey    string
	PeriodStart time.Time
	Amount      int
	Limit       int
}

// Decision is the result of evaluating stateless rules. If Rejection is empty the caller
// must still atomically consume every claim in Claims (in order) before accepting.
type Decision struct {
	Rejection RejectionCode
	Points    int
	Claims    []QuotaClaim
	// CreditAmount is the credit cost of a paid vote (0 for free votes).
	CreditAmount int64
}

// Decide evaluates the stateless voting rules for cmd at instant now (the database
// transaction time). Stateful quota checks are expressed as Claims.
func Decide(campaign CampaignSnapshot, candidate CandidateSnapshot, cmd CastVoteCommand, now time.Time) (Decision, error) {
	// The access policy comes first: it is checked before quota and credit, and a request that
	// the actor is not allowed to make is not a stored business outcome.
	if required := campaign.Rules.EffectiveMinIdentity(); !cmd.Identity.AtLeast(required) {
		return Decision{}, &AccessDeniedError{Required: required}
	}
	if minAge := campaign.Rules.MinAccountAgeSeconds; minAge > 0 {
		// Unknown age (an old token without the claim) fails closed; a refreshed token carries it.
		eligibleAt := cmd.AccountCreatedAt.Add(time.Duration(minAge) * time.Second)
		if cmd.AccountCreatedAt.IsZero() || now.Before(eligibleAt) {
			e := &AccessDeniedError{Required: campaign.Rules.EffectiveMinIdentity(), TooNew: true}
			if !cmd.AccountCreatedAt.IsZero() {
				e.EligibleAt = eligibleAt
			}
			return Decision{}, e
		}
	}
	if maxAge := campaign.Rules.OtpMaxAgeSeconds; maxAge > 0 {
		// Step-up check runs before campaign window / quota / idempotency so unverified attempts never poison idempotency keys.
		if cmd.OtpVerifiedAt.IsZero() || now.After(cmd.OtpVerifiedAt.Add(time.Duration(maxAge)*time.Second)) {
			return Decision{}, &OtpRequiredError{MaxAgeSeconds: maxAge}
		}
	}
	if !campaign.AcceptsVotesAt(now) {
		return Decision{Rejection: RejectCampaignNotAccepting}, nil
	}
	if candidate.Status != CandidateActive {
		return Decision{Rejection: RejectCandidateNotEligible}, nil
	}
	rules := campaign.Rules
	if cmd.VoteCount > rules.MaxVotesPerRequest {
		return Decision{Rejection: RejectVoteCountExceeded}, nil
	}

	periodStart, err := QuotaPeriodStart(campaign, now)
	if err != nil {
		return Decision{}, err
	}

	var claims []QuotaClaim
	var points int
	var amount int64
	switch cmd.VoteType {
	case VoteFree:
		points = cmd.VoteCount * rules.FreeVotePoints
		claims = append(claims, QuotaClaim{
			Scope:       ScopeFreeActorCampaign,
			ScopeKey:    FreeCampaignScopeKey(cmd.CampaignID, cmd.ActorID),
			PeriodStart: periodStart,
			Amount:      cmd.VoteCount,
			Limit:       rules.FreeVotesPerPeriod,
		})
		if limit := rules.FreeVotesPerCandidatePerPeriod; limit != nil {
			claims = append(claims, QuotaClaim{
				Scope:       ScopeFreeActorCandidate,
				ScopeKey:    FreeCandidateScopeKey(cmd.CampaignID, cmd.CandidateID, cmd.ActorID),
				PeriodStart: periodStart,
				Amount:      cmd.VoteCount,
				Limit:       *limit,
			})
		}
	case VotePaid:
		// Paid votes never consume the free allowance (separate budgets).
		if !rules.PaidVotingEnabled() {
			return Decision{Rejection: RejectPaidVotingDisabled}, nil
		}
		points = cmd.VoteCount * rules.PaidVotePoints
		amount = int64(cmd.VoteCount) * int64(rules.PaidVotePrice)
		if limit := rules.PaidVotesPerPeriod; limit != nil {
			claims = append(claims, QuotaClaim{
				Scope:       ScopePaidActorCampaign,
				ScopeKey:    PaidCampaignScopeKey(cmd.CampaignID, cmd.ActorID),
				PeriodStart: periodStart,
				Amount:      cmd.VoteCount,
				Limit:       *limit,
			})
		}
	default:
		return Decision{}, fmt.Errorf("unknown vote type %q", cmd.VoteType)
	}

	// A claim larger than its limit can never succeed. This check is required, not an
	// optimisation: the conditional upsert only guards the UPDATE branch, so the first
	// INSERT of a counter row would otherwise bypass the limit.
	for _, c := range claims {
		if c.Amount > c.Limit {
			return Decision{Rejection: RejectQuotaExceeded}, nil
		}
	}

	// Fixed lock order prevents deadlocks between concurrent requests of the same actor.
	sort.Slice(claims, func(i, j int) bool { return claims[i].ScopeKey < claims[j].ScopeKey })

	return Decision{Points: points, Claims: claims, CreditAmount: amount}, nil
}

// QuotaPeriodStart is the start of the quota period that contains now: the campaign start, or local midnight in the
// campaign's timezone. Voting and the read-only quota view both use it.
func QuotaPeriodStart(campaign CampaignSnapshot, now time.Time) (time.Time, error) {
	switch campaign.Rules.QuotaPeriod {
	case QuotaPeriodCampaign:
		return campaign.StartsAt, nil
	case QuotaPeriodDay:
		loc, err := time.LoadLocation(campaign.Timezone)
		if err != nil {
			return time.Time{}, fmt.Errorf("campaign %s timezone: %w", campaign.CampaignID, err)
		}
		local := now.In(loc)
		return time.Date(local.Year(), local.Month(), local.Day(), 0, 0, 0, 0, loc), nil
	}
	return time.Time{}, fmt.Errorf("campaign %s: unknown quota period %q", campaign.CampaignID, campaign.Rules.QuotaPeriod)
}
