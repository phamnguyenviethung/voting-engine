package creditclient

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
)

func reserve(c *Client, amount int64) error {
	_, err := c.Reserve(context.Background(), voting.ReservationRequest{
		ReservationKey: uuid.New(), AccountID: "a", CampaignID: uuid.New(), Amount: amount})
	return err
}

func okBody(w http.ResponseWriter) {
	w.WriteHeader(http.StatusCreated)
	_, _ = w.Write([]byte(`{"reservation_id":"` + uuid.NewString() + `","state":"RESERVED"}`))
}

// A credit-service that keeps failing opens the breaker: further calls fail at once without reaching it, and one probe
// after the open period closes the breaker again once credit-service is back.
func TestBreakerOpensAndRecovers(t *testing.T) {
	var calls atomic.Int32
	var down atomic.Bool
	down.Store(true)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		if down.Load() {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		okBody(w)
	}))
	defer srv.Close()
	c := New(srv.URL, "t", time.Second, 1).WithLimits(8, 3, time.Minute)
	clock := time.Now()
	c.guard.now = func() time.Time { return clock }

	for range 3 {
		if err := reserve(c, 1); err == nil || errors.Is(err, voting.ErrCreditUnavailable) {
			t.Fatalf("a failing call returns its own error, got %v", err)
		}
	}
	before := calls.Load()
	if err := reserve(c, 1); !errors.Is(err, voting.ErrCreditUnavailable) {
		t.Fatalf("open breaker: %v", err)
	}
	if calls.Load() != before {
		t.Fatal("an open breaker must not call credit-service")
	}

	clock = clock.Add(2 * time.Minute) // half open: one probe
	if err := reserve(c, 1); err == nil || errors.Is(err, voting.ErrCreditUnavailable) {
		t.Fatalf("the probe reaches credit-service and fails: %v", err)
	}
	if err := reserve(c, 1); !errors.Is(err, voting.ErrCreditUnavailable) {
		t.Fatalf("a failed probe reopens the breaker: %v", err)
	}

	down.Store(false)
	clock = clock.Add(2 * time.Minute)
	if err := reserve(c, 1); err != nil {
		t.Fatalf("a successful probe: %v", err)
	}
	if err := reserve(c, 1); err != nil {
		t.Fatalf("the breaker closes after a successful probe: %v", err)
	}
}

// Answers that show credit-service works (insufficient credit, other rejections) never open the breaker.
func TestAnswersFromAWorkingServiceDoNotCountAsFailures(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusConflict)
		_, _ = w.Write([]byte(`{"error":{"code":"INSUFFICIENT_CREDIT"}}`))
	}))
	defer srv.Close()
	c := New(srv.URL, "t", time.Second, 1).WithLimits(8, 2, time.Minute)
	for range 10 {
		if err := reserve(c, 1); !errors.Is(err, voting.ErrInsufficientCredit) {
			t.Fatalf("got %v", err)
		}
	}
}

// Only the failure count in a row opens the breaker: a success in between resets it.
func TestSuccessResetsTheFailureCount(t *testing.T) {
	var n atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if n.Add(1)%3 != 0 { // two failures, then a success
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		okBody(w)
	}))
	defer srv.Close()
	c := New(srv.URL, "t", time.Second, 1).WithLimits(8, 3, time.Minute)
	for range 9 {
		if err := reserve(c, 1); errors.Is(err, voting.ErrCreditUnavailable) {
			t.Fatal("the breaker opened although no three calls failed in a row")
		}
	}
}

// The bulkhead admits at most maxInFlight reservations; the next one fails at once instead of waiting on credit-service.
func TestBulkheadLimitsReservationsInFlight(t *testing.T) {
	release := make(chan struct{})
	var inFlight, peak atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		cur := inFlight.Add(1)
		for p := peak.Load(); cur > p && !peak.CompareAndSwap(p, cur); p = peak.Load() {
		}
		<-release
		inFlight.Add(-1)
		okBody(w)
	}))
	defer srv.Close()
	c := New(srv.URL, "t", 5*time.Second, 1).WithLimits(2, 5, time.Minute)

	var wg sync.WaitGroup
	for range 2 {
		wg.Add(1)
		go func() { defer wg.Done(); _ = reserve(c, 1) }()
	}
	for inFlight.Load() < 2 {
		time.Sleep(time.Millisecond)
	}
	if err := reserve(c, 1); !errors.Is(err, voting.ErrCreditUnavailable) {
		t.Fatalf("the third reservation must fail at once: %v", err)
	}
	close(release)
	wg.Wait()
	if peak.Load() > 2 {
		t.Fatalf("peak in flight %d, limit 2", peak.Load())
	}
	if err := reserve(c, 1); err != nil {
		t.Fatalf("the slots are free again: %v", err)
	}
}
