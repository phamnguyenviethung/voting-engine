package voting

import (
	"testing"
	"time"

	"github.com/google/uuid"
)

// The view must read exactly the counters a vote writes: the scope keys come from the same functions as the claims.
func TestQuotaScopeKeysAreTheKeysAVoteClaims(t *testing.T) {
	c := testCampaign()
	c.Rules.FreeVotesPerCandidatePerPeriod = intPtr(2)
	c.Rules.PaidVotePrice, c.Rules.PaidVotePoints, c.Rules.PaidVotesPerPeriod = 100, 10, intPtr(4)
	c.Rules.MinIdentity = IdentityAccount
	cand := CandidateSnapshot{CandidateID: uuid.New(), Status: CandidateActive}
	keys := map[string]bool{}
	for _, k := range c.QuotaScopeKeys("actor-1", []CandidateSnapshot{cand}) {
		keys[k] = true
	}
	for _, vt := range []VoteType{VoteFree, VotePaid} {
		cmd := CastVoteCommand{ActorID: "actor-1", Identity: IdentityAccount, CampaignID: c.CampaignID, CandidateID: cand.CandidateID, VoteType: vt, VoteCount: 1}
		d, err := Decide(c, cand, cmd, testStart.Add(time.Hour))
		if err != nil || d.Rejection != "" {
			t.Fatalf("%s: %+v %v", vt, d, err)
		}
		for _, claim := range d.Claims {
			if !keys[claim.ScopeKey] {
				t.Errorf("%s vote claims %s, which the quota view does not read", vt, claim.ScopeKey)
			}
		}
	}
}

func TestQuotaViewReportsUsedAndRemaining(t *testing.T) {
	c := testCampaign() // 10 free votes per day, Asia/Ho_Chi_Minh
	c.Rules.FreeVotesPerCandidatePerPeriod = intPtr(3)
	c.Rules.PaidVotePrice, c.Rules.PaidVotePoints, c.Rules.PaidVotesPerPeriod = 100, 10, intPtr(5)
	c.Rules.MinIdentity = IdentityAccount
	a := CandidateSnapshot{CandidateID: uuid.New(), Status: CandidateActive}
	b := CandidateSnapshot{CandidateID: uuid.New(), Status: CandidateActive}
	gone := CandidateSnapshot{CandidateID: uuid.New(), Status: CandidateWithdrawn}
	usage := map[string]int{
		FreeCampaignScopeKey(c.CampaignID, "u"):                 4,
		FreeCandidateScopeKey(c.CampaignID, a.CandidateID, "u"): 3,
		PaidCampaignScopeKey(c.CampaignID, "u"):                 5,
		FreeCampaignScopeKey(c.CampaignID, "someone-else"):      9, // not this actor
	}
	now := time.Date(2026, 12, 2, 10, 0, 0, 0, time.UTC) // 17:00 local on Dec 2

	v, err := c.QuotaView("u", []CandidateSnapshot{a, b, gone}, usage, now)
	if err != nil {
		t.Fatal(err)
	}
	if v.Free.Limit != 10 || v.Free.Used != 4 || v.Free.Remaining != 6 {
		t.Errorf("free = %+v", v.Free.QuotaBudget)
	}
	if len(v.Free.Candidates) != 2 || v.Free.Candidates[0].Remaining != 0 || v.Free.Candidates[1].Remaining != 3 {
		t.Errorf("per candidate (withdrawn candidates are left out) = %+v", v.Free.Candidates)
	}
	if v.Paid == nil || v.Paid.Used != 5 || *v.Paid.Remaining != 0 || *v.Paid.Limit != 5 || v.Paid.Price != 100 {
		t.Errorf("paid = %+v", v.Paid)
	}
	if v.MinIdentity != IdentityAccount || !v.AcceptingVotes || v.MaxVotesPerRequest != 5 {
		t.Errorf("view = %+v", v)
	}
	loc, _ := time.LoadLocation("Asia/Ho_Chi_Minh")
	if want := time.Date(2026, 12, 2, 0, 0, 0, 0, loc); !v.PeriodStart.Equal(want) {
		t.Errorf("period start = %s, want %s", v.PeriodStart, want)
	}
	if want := time.Date(2026, 12, 3, 0, 0, 0, 0, loc); !v.ResetsAt.Equal(want) {
		t.Errorf("resets at = %s, want local midnight %s", v.ResetsAt, want)
	}
}

func TestQuotaViewWithoutPaidVotesOrCaps(t *testing.T) {
	c := testCampaign()
	v, err := c.QuotaView("u", nil, nil, testStart.Add(time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if v.Paid != nil || v.Free.PerCandidateLimit != nil || v.Free.Remaining != 10 {
		t.Errorf("view = %+v", v)
	}
	c.Rules.PaidVotePrice, c.Rules.PaidVotePoints, c.Rules.MinIdentity = 100, 10, IdentityAccount // paid votes, no cap
	v, _ = c.QuotaView("u", nil, nil, testStart.Add(time.Hour))
	if v.Paid == nil || v.Paid.Limit != nil || v.Paid.Remaining != nil {
		t.Errorf("uncapped paid = %+v", v.Paid)
	}
}

func TestQuotaViewOfACampaignPeriodEndsWithTheCampaign(t *testing.T) {
	c := testCampaign()
	c.Rules.QuotaPeriod = QuotaPeriodCampaign
	v, err := c.QuotaView("u", nil, nil, testStart.Add(50*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if !v.PeriodStart.Equal(testStart) || !v.ResetsAt.Equal(testEnd) {
		t.Errorf("period %s – %s, want the campaign window", v.PeriodStart, v.ResetsAt)
	}
}

func TestUsedBeyondTheLimitNeverShowsNegativeRemaining(t *testing.T) {
	c := testCampaign()
	usage := map[string]int{FreeCampaignScopeKey(c.CampaignID, "u"): 99} // e.g. the limit was lowered by a new rule set
	v, _ := c.QuotaView("u", nil, usage, testStart.Add(time.Hour))
	if v.Free.Remaining != 0 {
		t.Errorf("remaining = %d", v.Free.Remaining)
	}
}
