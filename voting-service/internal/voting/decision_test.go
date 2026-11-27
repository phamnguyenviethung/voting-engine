package voting

import (
	"bytes"
	"errors"
	"testing"
	"time"

	"github.com/google/uuid"
)

var (
	testStart = time.Date(2026, 12, 1, 0, 0, 0, 0, time.UTC)
	testEnd   = time.Date(2026, 12, 8, 0, 0, 0, 0, time.UTC)
)

func intPtr(v int) *int { return &v }

func testCampaign() CampaignSnapshot {
	return CampaignSnapshot{
		CampaignID:      uuid.New(),
		Status:          CampaignActive,
		StartsAt:        testStart,
		EndsAt:          testEnd,
		Timezone:        "Asia/Ho_Chi_Minh",
		SnapshotVersion: 1,
		RuleSetVersion:  1,
		Rules: Rules{
			FreeVotesPerPeriod: 10,
			QuotaPeriod:        QuotaPeriodDay,
			MaxVotesPerRequest: 5,
			FreeVotePoints:     1,
		},
	}
}

func testCommand(c CampaignSnapshot) CastVoteCommand {
	return CastVoteCommand{
		ActorID:        "actor-1",
		Identity:       IdentityAccount,
		CampaignID:     c.CampaignID,
		CandidateID:    uuid.New(),
		VoteType:       VoteFree,
		VoteCount:      1,
		IdempotencyKey: "key-1",
	}
}

func activeCandidate(cmd CastVoteCommand) CandidateSnapshot {
	return CandidateSnapshot{CandidateID: cmd.CandidateID, Status: CandidateActive}
}

func TestAcceptsVotesAtWindowBoundaries(t *testing.T) {
	c := testCampaign()
	tests := []struct {
		name string
		now  time.Time
		want bool
	}{
		{"before start", testStart.Add(-time.Nanosecond), false},
		{"exactly at start is inclusive", testStart, true},
		{"inside window", testStart.Add(time.Hour), true},
		{"just before end", testEnd.Add(-time.Nanosecond), true},
		{"exactly at end is exclusive", testEnd, false},
		{"after end", testEnd.Add(time.Second), false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := c.AcceptsVotesAt(tt.now); got != tt.want {
				t.Fatalf("AcceptsVotesAt(%s) = %v, want %v", tt.now, got, tt.want)
			}
		})
	}
}

func TestAcceptsVotesAtByStatus(t *testing.T) {
	now := testStart.Add(time.Hour)
	accepting := map[CampaignStatus]bool{CampaignScheduled: true, CampaignActive: true}
	for _, s := range []CampaignStatus{CampaignDraft, CampaignScheduled, CampaignActive, CampaignPaused,
		CampaignEnded, CampaignFinalizing, CampaignFinalized, CampaignCancelled} {
		c := testCampaign()
		c.Status = s
		if got := c.AcceptsVotesAt(now); got != accepting[s] {
			t.Errorf("status %s: AcceptsVotesAt = %v, want %v", s, got, accepting[s])
		}
	}
}

func TestDecideRejections(t *testing.T) {
	now := testStart.Add(time.Hour)
	tests := []struct {
		name   string
		mutate func(*CampaignSnapshot, *CandidateSnapshot, *CastVoteCommand)
		want   RejectionCode
	}{
		{"paused campaign", func(c *CampaignSnapshot, _ *CandidateSnapshot, _ *CastVoteCommand) { c.Status = CampaignPaused }, RejectCampaignNotAccepting},
		{"withdrawn candidate", func(_ *CampaignSnapshot, cand *CandidateSnapshot, _ *CastVoteCommand) {
			cand.Status = CandidateWithdrawn
		}, RejectCandidateNotEligible},
		{"too many votes per request", func(_ *CampaignSnapshot, _ *CandidateSnapshot, cmd *CastVoteCommand) { cmd.VoteCount = 6 }, RejectVoteCountExceeded},
		{"free votes disabled", func(c *CampaignSnapshot, _ *CandidateSnapshot, _ *CastVoteCommand) { c.Rules.FreeVotesPerPeriod = 0 }, RejectQuotaExceeded},
		{"amount above candidate limit", func(c *CampaignSnapshot, _ *CandidateSnapshot, cmd *CastVoteCommand) {
			c.Rules.FreeVotesPerCandidatePerPeriod = intPtr(2)
			cmd.VoteCount = 3
		}, RejectQuotaExceeded},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			c := testCampaign()
			cmd := testCommand(c)
			cand := activeCandidate(cmd)
			tt.mutate(&c, &cand, &cmd)

			d, err := Decide(c, cand, cmd, now)
			if err != nil {
				t.Fatal(err)
			}
			if d.Rejection != tt.want {
				t.Fatalf("rejection = %q, want %q", d.Rejection, tt.want)
			}
			if len(d.Claims) != 0 {
				t.Fatalf("rejected decision must not carry claims, got %d", len(d.Claims))
			}
		})
	}
}

func TestDecideAcceptedProducesSortedClaims(t *testing.T) {
	c := testCampaign()
	c.Rules.FreeVotesPerCandidatePerPeriod = intPtr(3)
	c.Rules.FreeVotePoints = 2
	cmd := testCommand(c)
	cmd.VoteCount = 3

	d, err := Decide(c, activeCandidate(cmd), cmd, testStart.Add(time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if d.Rejection != "" {
		t.Fatalf("unexpected rejection %q", d.Rejection)
	}
	if d.Points != 6 {
		t.Fatalf("points = %d, want 6", d.Points)
	}
	if len(d.Claims) != 2 {
		t.Fatalf("claims = %d, want 2", len(d.Claims))
	}
	if d.Claims[0].ScopeKey >= d.Claims[1].ScopeKey {
		t.Fatalf("claims not sorted by scope key: %q, %q", d.Claims[0].ScopeKey, d.Claims[1].ScopeKey)
	}
	for _, cl := range d.Claims {
		if cl.Amount != 3 {
			t.Fatalf("claim %s amount = %d, want 3", cl.Scope, cl.Amount)
		}
	}
}

func TestQuotaPeriodStartUsesCampaignTimezone(t *testing.T) {
	c := testCampaign() // Asia/Ho_Chi_Minh, UTC+7
	cmd := testCommand(c)
	loc, _ := time.LoadLocation("Asia/Ho_Chi_Minh")

	tests := []struct {
		name string
		now  time.Time
		want time.Time
	}{
		// 16:59:59 UTC = 23:59:59 local on Dec 2 → period Dec 2 local.
		{"last second of local day", time.Date(2026, 12, 2, 16, 59, 59, 0, time.UTC), time.Date(2026, 12, 2, 0, 0, 0, 0, loc)},
		// 17:00 UTC = 00:00 local on Dec 3 → new period although still Dec 2 in UTC.
		{"local midnight", time.Date(2026, 12, 2, 17, 0, 0, 0, time.UTC), time.Date(2026, 12, 3, 0, 0, 0, 0, loc)},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			d, err := Decide(c, activeCandidate(cmd), cmd, tt.now)
			if err != nil {
				t.Fatal(err)
			}
			if got := d.Claims[0].PeriodStart; !got.Equal(tt.want) {
				t.Fatalf("period start = %s, want %s", got, tt.want)
			}
		})
	}

	c.Rules.QuotaPeriod = QuotaPeriodCampaign
	d, err := Decide(c, activeCandidate(cmd), cmd, testStart.Add(50*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	if !d.Claims[0].PeriodStart.Equal(testStart) {
		t.Fatalf("campaign period start = %s, want %s", d.Claims[0].PeriodStart, testStart)
	}
}

func TestFingerprint(t *testing.T) {
	c := testCampaign()
	a := testCommand(c)
	b := a
	b.IdempotencyKey = "other-key" // key is not part of the fingerprint
	if !bytes.Equal(a.Fingerprint(), b.Fingerprint()) {
		t.Fatal("same payload must produce the same fingerprint")
	}
	b.VoteCount = 2
	if bytes.Equal(a.Fingerprint(), b.Fingerprint()) {
		t.Fatal("different vote_count must change the fingerprint")
	}
	b = a
	b.CandidateID = uuid.New()
	if bytes.Equal(a.Fingerprint(), b.Fingerprint()) {
		t.Fatal("different candidate must change the fingerprint")
	}
}

func TestCommandValidate(t *testing.T) {
	c := testCampaign()
	tests := []struct {
		name   string
		mutate func(*CastVoteCommand)
		ok     bool
	}{
		{"valid", func(*CastVoteCommand) {}, true},
		{"missing actor", func(cmd *CastVoteCommand) { cmd.ActorID = "" }, false},
		{"missing key", func(cmd *CastVoteCommand) { cmd.IdempotencyKey = "" }, false},
		{"key with space", func(cmd *CastVoteCommand) { cmd.IdempotencyKey = "a b" }, false},
		{"missing candidate", func(cmd *CastVoteCommand) { cmd.CandidateID = uuid.Nil }, false},
		{"zero votes", func(cmd *CastVoteCommand) { cmd.VoteCount = 0 }, false},
		{"too many votes", func(cmd *CastVoteCommand) { cmd.VoteCount = MaxVoteCount + 1 }, false},
		{"paid", func(cmd *CastVoteCommand) { cmd.VoteType = VotePaid }, true},
		{"unknown type", func(cmd *CastVoteCommand) { cmd.VoteType = "GIFT" }, false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			cmd := testCommand(c)
			tt.mutate(&cmd)
			err := cmd.Validate()
			var ve *ValidationError
			if tt.ok && err != nil {
				t.Fatalf("unexpected error: %v", err)
			}
			if !tt.ok && !errors.As(err, &ve) {
				t.Fatalf("want ValidationError, got %v", err)
			}
		})
	}
}

func TestSnapshotValidate(t *testing.T) {
	c := testCampaign()
	c.Candidates = []CandidateSnapshot{{CandidateID: uuid.New(), Status: CandidateActive}}
	if err := c.Validate(); err != nil {
		t.Fatalf("valid snapshot rejected: %v", err)
	}

	bad := c
	bad.EndsAt = bad.StartsAt
	bad.Timezone = "Mars/Olympus"
	bad.Candidates = []CandidateSnapshot{c.Candidates[0], c.Candidates[0]}
	if err := bad.Validate(); err == nil {
		t.Fatal("invalid snapshot accepted")
	}
}

func TestDecidePaidVotes(t *testing.T) {
	now := testStart.Add(time.Hour)
	c := testCampaign()
	cmd := testCommand(c)
	cmd.Identity = IdentityAccount // paid campaigns admit accounts only
	cmd.VoteType = VotePaid
	cmd.VoteCount = 3

	d, err := Decide(c, activeCandidate(cmd), cmd, now)
	if err != nil || d.Rejection != RejectPaidVotingDisabled {
		t.Fatalf("paid voting disabled: %+v %v", d, err)
	}

	c.Rules.PaidVotePrice, c.Rules.PaidVotePoints = 50, 10
	c.Rules.FreeVotesPerPeriod = 0 // free allowance must not matter for paid votes
	d, err = Decide(c, activeCandidate(cmd), cmd, now)
	if err != nil || d.Rejection != "" {
		t.Fatalf("paid vote: %+v %v", d, err)
	}
	if d.Points != 30 || d.CreditAmount != 150 || len(d.Claims) != 0 {
		t.Fatalf("paid decision = %+v, want 30 points, 150 credits, no claims", d)
	}

	c.Rules.PaidVotesPerPeriod = intPtr(2)
	d, _ = Decide(c, activeCandidate(cmd), cmd, now)
	if d.Rejection != RejectQuotaExceeded {
		t.Fatalf("anti-whale cap: %+v", d)
	}
	cmd.VoteCount = 2
	d, _ = Decide(c, activeCandidate(cmd), cmd, now)
	if len(d.Claims) != 1 || d.Claims[0].Scope != ScopePaidActorCampaign {
		t.Fatalf("paid claim = %+v", d.Claims)
	}
}

func TestEffectiveMinIdentityDefaults(t *testing.T) {
	free := Rules{}
	paid := Rules{PaidVotePrice: 10}
	if got := free.EffectiveMinIdentity(); got != IdentityAccount {
		t.Errorf("free campaign default = %s, want ACCOUNT", got)
	}
	if got := paid.EffectiveMinIdentity(); got != IdentityAccount {
		t.Errorf("paid campaign default = %s, want ACCOUNT", got)
	}
	if got := (Rules{PaidVotePrice: 10, MinIdentity: IdentityVerifiedAccount}).EffectiveMinIdentity(); got != IdentityVerifiedAccount {
		t.Errorf("explicit policy = %s", got)
	}
}

func TestRulesValidateMinIdentity(t *testing.T) {
	base := Rules{FreeVotesPerPeriod: 1, QuotaPeriod: QuotaPeriodDay, MaxVotesPerRequest: 1, FreeVotePoints: 1,
		PaidVotePrice: 10, PaidVotePoints: 2}
	if err := base.Validate(); err != nil {
		t.Fatalf("paid rules with the default policy must be valid: %v", err)
	}
	for _, level := range []IdentityLevel{"GUEST", "ROOT"} {
		paidBad := base
		paidBad.MinIdentity = level
		if err := paidBad.Validate(); err == nil {
			t.Fatalf("paid campaign with min_identity=%q must be invalid", level)
		}
		freeBad := Rules{FreeVotesPerPeriod: 1, QuotaPeriod: QuotaPeriodDay, MaxVotesPerRequest: 1, FreeVotePoints: 1, MinIdentity: level}
		if err := freeBad.Validate(); err == nil {
			t.Fatalf("free campaign with min_identity=%q must be invalid", level)
		}
	}
	free := Rules{FreeVotesPerPeriod: 1, QuotaPeriod: QuotaPeriodDay, MaxVotesPerRequest: 1, FreeVotePoints: 1, MinIdentity: IdentityAccount}
	if err := free.Validate(); err != nil {
		t.Fatalf("free campaign with ACCOUNT must be valid: %v", err)
	}
}

func TestDecideEnforcesTheAccessPolicyBeforeAnythingElse(t *testing.T) {
	c := testCampaign()
	c.Rules.MinIdentity = IdentityAccount
	cmd := testCommand(c)
	candidate := CandidateSnapshot{CandidateID: cmd.CandidateID, Status: CandidateActive}
	now := testStart.Add(time.Hour)

	cmd.Identity = ""
	_, err := Decide(c, candidate, cmd, now)
	var denied *AccessDeniedError
	if !errors.As(err, &denied) || denied.Required != IdentityAccount || denied.Code() != "ACCOUNT_REQUIRED" {
		t.Fatalf("unset identity: %v", err)
	}
	// even a request that would also fail for another reason reports the access problem first
	c.Status = CampaignPaused
	if _, err := Decide(c, candidate, cmd, now); !errors.As(err, &denied) {
		t.Fatalf("access policy must come before campaign state: %v", err)
	}
	c.Status = CampaignActive

	for _, level := range []IdentityLevel{IdentityAccount, IdentityVerifiedAccount} {
		cmd.Identity = level
		if d, err := Decide(c, candidate, cmd, now); err != nil || d.Rejection != "" {
			t.Fatalf("%s: %+v %v", level, d, err)
		}
	}

	c.Rules.MinIdentity = IdentityVerifiedAccount
	cmd.Identity = IdentityAccount
	_, err = Decide(c, candidate, cmd, now)
	if !errors.As(err, &denied) || denied.Code() != "VERIFICATION_REQUIRED" {
		t.Fatalf("account in a verified campaign: %v", err)
	}
}

func TestIdentityLevelsAreOrdered(t *testing.T) {
	if !IdentityVerifiedAccount.AtLeast(IdentityAccount) || !IdentityAccount.AtLeast(IdentityAccount) {
		t.Fatal("higher or equal levels satisfy requirements")
	}
	if IdentityAccount.AtLeast(IdentityVerifiedAccount) {
		t.Fatal("lower levels must not satisfy higher requirements")
	}
	if IdentityLevel("").AtLeast(IdentityAccount) || IdentityLevel("GUEST").AtLeast(IdentityAccount) {
		t.Fatal("an unset or guest level must not satisfy ACCOUNT")
	}
}

func TestDecideRequiresAMinimumAccountAge(t *testing.T) {
	now := testStart.Add(time.Hour)
	c := testCampaign()
	c.Rules.MinIdentity = IdentityAccount
	c.Rules.MinAccountAgeSeconds = 3600
	cmd := testCommand(c)
	cmd.Identity = IdentityAccount
	cand := activeCandidate(cmd)

	cmd.AccountCreatedAt = now.Add(-10 * time.Minute)
	_, err := Decide(c, cand, cmd, now)
	var denied *AccessDeniedError
	if !errors.As(err, &denied) || denied.Code() != "ACCOUNT_TOO_NEW" || !denied.EligibleAt.Equal(now.Add(50*time.Minute)) {
		t.Fatalf("young account: %v", err)
	}

	cmd.AccountCreatedAt = time.Time{} // a token without the claim fails closed
	if _, err := Decide(c, cand, cmd, now); !errors.As(err, &denied) || denied.Code() != "ACCOUNT_TOO_NEW" || !denied.EligibleAt.IsZero() {
		t.Fatalf("unknown age: %v", err)
	}

	cmd.AccountCreatedAt = now.Add(-time.Hour) // exactly old enough
	if d, err := Decide(c, cand, cmd, now); err != nil || d.Rejection != "" {
		t.Fatalf("old enough: %+v %v", d, err)
	}
}

func TestDecideRequiresFreshEmailOtpWhenConfigured(t *testing.T) {
	now := testStart.Add(time.Hour)
	c := testCampaign()
	c.Rules.OtpMaxAgeSeconds = 300
	cmd := testCommand(c)
	cmd.Identity = IdentityAccount
	cand := activeCandidate(cmd)

	// Missing otp_verified_at fails closed before window/quota checks.
	var otpReq *OtpRequiredError
	if _, err := Decide(c, cand, cmd, now); !errors.As(err, &otpReq) || otpReq.MaxAgeSeconds != 300 {
		t.Fatalf("missing otp_verified_at: %v", err)
	}

	// Expired otp_verified_at (301s ago) is refused.
	cmd.OtpVerifiedAt = now.Add(-301 * time.Second)
	if _, err := Decide(c, cand, cmd, now); !errors.As(err, &otpReq) || otpReq.MaxAgeSeconds != 300 {
		t.Fatalf("stale otp_verified_at: %v", err)
	}

	// Boundary (300s ago) and fresh verification succeed.
	cmd.OtpVerifiedAt = now.Add(-300 * time.Second)
	if d, err := Decide(c, cand, cmd, now); err != nil || d.Rejection != "" {
		t.Fatalf("exact boundary otp_verified_at: %+v %v", d, err)
	}
}

func TestAccountAgeAndFreezeRulesAreValidated(t *testing.T) {
	r := testCampaign().Rules
	r.MinAccountAgeSeconds = 60 // default min_identity is ACCOUNT, so account age is valid
	if err := r.Validate(); err != nil {
		t.Fatalf("min_account_age_seconds with default min_identity must be valid: %v", err)
	}
	r.MinIdentity = "GUEST"
	if err := r.Validate(); err == nil {
		t.Fatal("min_identity GUEST must be refused")
	}
	r.RankingFreezeSeconds = MaxRankingFreezeSeconds + 1
	if err := r.Validate(); err == nil {
		t.Fatal("a freeze above the maximum must be refused")
	}
	c := testCampaign()
	c.Rules.RankingFreezeSeconds = 600
	if at, ok := c.RankingFreezeAt(); !ok || !at.Equal(c.EndsAt.Add(-10*time.Minute)) {
		t.Fatalf("freeze at %v %v", at, ok)
	}
}

func TestResultOfficial(t *testing.T) {
	c := testCampaign()
	for status, want := range map[CampaignStatus]bool{CampaignActive: false, CampaignEnded: false, CampaignFinalizing: true,
		CampaignFinalized: true, CampaignCertified: true} {
		c.Status = status
		if c.ResultOfficial() != want {
			t.Errorf("no review period, %s: %v", status, !want)
		}
	}
	c.Rules.ReviewPeriodSeconds = 3600
	for status, want := range map[CampaignStatus]bool{CampaignFinalizing: false, CampaignFinalized: false, CampaignCertified: true} {
		c.Status = status
		if c.ResultOfficial() != want {
			t.Errorf("review period, %s: %v", status, !want)
		}
	}
}
