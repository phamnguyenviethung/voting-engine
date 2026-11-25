package creditclient

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
)

func TestReserve(t *testing.T) {
	id := uuid.New()
	var calls atomic.Int32
	campaign := uuid.New()
	var wrongCampaign atomic.Bool
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n := calls.Add(1)
		var req reserveRequest
		_ = json.NewDecoder(r.Body).Decode(&req)
		if req.CampaignID != campaign {
			wrongCampaign.Store(true)
		}
		switch {
		case req.Amount > 1000:
			w.WriteHeader(http.StatusConflict)
			_, _ = w.Write([]byte(`{"error":{"code":"INSUFFICIENT_CREDIT"}}`))
		case req.AccountID == "flaky" && n == 1:
			w.WriteHeader(http.StatusServiceUnavailable)
		case req.AccountID == "slow":
			time.Sleep(200 * time.Millisecond)
		default:
			w.WriteHeader(http.StatusCreated)
			_ = json.NewEncoder(w).Encode(reserveResponse{ReservationID: id, State: "RESERVED"})
		}
	}))
	defer srv.Close()
	c := New(srv.URL, "t0ken", 50*time.Millisecond, 3)
	ctx := context.Background()

	if r, err := c.Reserve(ctx, voting.ReservationRequest{ReservationKey: uuid.New(), AccountID: "a", CampaignID: campaign, Amount: 10}); err != nil || r.ReservationID != id {
		t.Fatalf("ok: %+v %v", r, err)
	}
	if _, err := c.Reserve(ctx, voting.ReservationRequest{ReservationKey: uuid.New(), AccountID: "a", CampaignID: campaign, Amount: 5000}); !errors.Is(err, voting.ErrInsufficientCredit) {
		t.Fatalf("insufficient: %v", err)
	}
	calls.Store(0)
	if _, err := c.Reserve(ctx, voting.ReservationRequest{ReservationKey: uuid.New(), AccountID: "flaky", CampaignID: campaign, Amount: 10}); err != nil || calls.Load() != 2 {
		t.Fatalf("retry on 503: err=%v calls=%d", err, calls.Load())
	}
	if _, err := c.Reserve(ctx, voting.ReservationRequest{ReservationKey: uuid.New(), AccountID: "slow", CampaignID: campaign, Amount: 10}); err == nil || errors.Is(err, voting.ErrInsufficientCredit) {
		t.Fatalf("timeout must be an unknown-outcome error, got %v", err)
	}
	if wrongCampaign.Load() {
		t.Fatal("every reservation request must carry the vote's campaign_id")
	}
}
