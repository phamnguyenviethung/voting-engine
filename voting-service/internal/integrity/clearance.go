package integrity

import (
	"context"
	"fmt"

	"github.com/google/uuid"
)

// Results is Voting Core's side of certification. Implemented by Voting Core's store.
type Results interface {
	// AwaitingReviewClearance lists campaigns whose review period has passed and whose latest final tally version is
	// not cleared.
	AwaitingReviewClearance(ctx context.Context) ([]uuid.UUID, error)
	// ClearReview announces that the latest final tally version may be certified; false if it already was.
	ClearReview(ctx context.Context, campaignID uuid.UUID) (tallyVersion int, cleared bool, err error)
}

// Clearance is the outcome of one attempt to clear a campaign's result for certification.
type Clearance struct {
	BlockingCases int // open cases that keep the result provisional; nothing is cleared while there are any
	Cleared       bool
	TallyVersion  int
	// Unscreened: cleared without a single signal to judge by, so no detector could have found anything.
	Unscreened bool
}

// Certifier clears final results for certification. It fails closed: a result stays provisional until this says
// otherwise, however long the review takes.
type Certifier struct {
	cases      CaseStore
	results    Results
	thresholds Thresholds
}

// NewCertifier returns a Certifier.
func NewCertifier(cases CaseStore, results Results, t Thresholds) *Certifier {
	return &Certifier{cases: cases, results: results, thresholds: t}
}

// Awaiting lists the campaigns to try to clear.
func (c *Certifier) Awaiting(ctx context.Context) ([]uuid.UUID, error) {
	return c.results.AwaitingReviewClearance(ctx)
}

// Clear runs the detectors one last time and clears the campaign's latest final tally version unless an open case
// that names actors remains. A case without actors (a share spike) is informational and does not block.
func (c *Certifier) Clear(ctx context.Context, campaignID uuid.UUID) (Clearance, error) {
	var out Clearance
	if _, err := c.cases.Scan(ctx, campaignID, c.thresholds); err != nil {
		return out, fmt.Errorf("final scan: %w", err)
	}
	var err error
	if out.BlockingCases, err = c.cases.CountBlockingCases(ctx, campaignID); err != nil || out.BlockingCases > 0 {
		return out, err
	}
	screened, err := c.cases.HasSignals(ctx, campaignID)
	if err != nil {
		return out, err
	}
	if out.TallyVersion, out.Cleared, err = c.results.ClearReview(ctx, campaignID); err != nil {
		return out, fmt.Errorf("clear review: %w", err)
	}
	out.Unscreened = !screened
	return out, nil
}
