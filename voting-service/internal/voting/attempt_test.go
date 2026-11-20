package voting

import (
	"testing"
	"time"

	"github.com/google/uuid"
)

func TestAttemptResolve(t *testing.T) {
	t0 := time.Date(2026, 12, 1, 0, 0, 0, 0, time.UTC)
	rejected := RejectQuotaExceeded
	tests := []struct {
		name    string
		a       Attempt
		now     time.Time
		outcome ResolutionOutcome
		reason  string
		abandon bool
	}{
		{"accepted", Attempt{State: AttemptAccepted}, t0, ResolutionCapture, "VOTE_ACCEPTED", false},
		{"rejected", Attempt{State: AttemptRejected, Rejection: &rejected}, t0, ResolutionRelease, "QUOTA_EXCEEDED", false},
		{"young pending", Attempt{State: AttemptReserved, CreatedAt: t0}, t0.Add(time.Minute), ResolutionPending, "IN_PROGRESS", false},
		{"old pending", Attempt{State: AttemptPendingReservation, CreatedAt: t0}, t0.Add(time.Hour), ResolutionRelease, "ATTEMPT_ABANDONED", true},
	}
	for _, tt := range tests {
		tt.a.ID = uuid.New()
		r, abandon := tt.a.Resolve(tt.now, 10*time.Minute)
		if r.AttemptID != tt.a.ID || r.Outcome != tt.outcome || r.Reason != tt.reason || abandon != tt.abandon {
			t.Errorf("%s: got %+v abandon=%v", tt.name, r, abandon)
		}
	}
}
