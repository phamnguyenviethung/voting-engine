// Package creditclient calls credit-service to reserve credit for paid votes.
package creditclient

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
)

// Client implements voting.CreditReserver over HTTP.
type Client struct {
	baseURL  string
	token    string // internal token credit-service requires on /internal/**
	http     *http.Client
	attempts int
}

// New returns a client for credit-service at baseURL. Each call is bounded by perTry and
// retried up to attempts times; retries are safe because reservations are idempotent by key.
func New(baseURL, internalToken string, perTry time.Duration, attempts int) *Client {
	return &Client{baseURL: baseURL, token: internalToken, http: &http.Client{Timeout: perTry}, attempts: max(attempts, 1)}
}

type reserveRequest struct {
	ReservationKey uuid.UUID `json:"reservation_key"`
	AccountID      string    `json:"account_id"`
	CampaignID     uuid.UUID `json:"campaign_id"`
	Amount         int64     `json:"amount"`
	TTLSeconds     int64     `json:"ttl_seconds"`
}

type reserveResponse struct {
	ReservationID uuid.UUID `json:"reservation_id"`
	State         string    `json:"state"`
}

type errorResponse struct {
	Error struct {
		Code string `json:"code"`
	} `json:"error"`
}

// Reserve implements voting.CreditReserver.
func (c *Client) Reserve(ctx context.Context, req voting.ReservationRequest) (voting.Reservation, error) {
	body, _ := json.Marshal(reserveRequest{
		ReservationKey: req.ReservationKey, AccountID: req.AccountID, CampaignID: req.CampaignID, Amount: req.Amount,
		TTLSeconds: int64(req.TTL / time.Second),
	})
	var lastErr error
	for i := range c.attempts {
		if i > 0 {
			select {
			case <-ctx.Done():
				return voting.Reservation{}, ctx.Err()
			case <-time.After(time.Duration(i) * 100 * time.Millisecond):
			}
		}
		res, retryable, err := c.reserveOnce(ctx, body)
		if err == nil || !retryable {
			return res, err
		}
		lastErr = err
	}
	return voting.Reservation{}, lastErr
}

func (c *Client) reserveOnce(ctx context.Context, body []byte) (voting.Reservation, bool, error) {
	httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+"/internal/v1/reservations", bytes.NewReader(body))
	if err != nil {
		return voting.Reservation{}, false, err
	}
	httpReq.Header.Set("Content-Type", "application/json")
	httpReq.Header.Set("X-Votee-Internal-Token", c.token)
	resp, err := c.http.Do(httpReq)
	if err != nil {
		return voting.Reservation{}, true, fmt.Errorf("credit-service unreachable: %w", err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))

	switch {
	case resp.StatusCode == http.StatusOK || resp.StatusCode == http.StatusCreated:
		var r reserveResponse
		if err := json.Unmarshal(raw, &r); err != nil || r.ReservationID == uuid.Nil {
			return voting.Reservation{}, true, fmt.Errorf("invalid reservation response %q", raw)
		}
		return voting.Reservation{ReservationID: r.ReservationID, State: r.State}, false, nil
	case resp.StatusCode == http.StatusConflict:
		var e errorResponse
		_ = json.Unmarshal(raw, &e)
		if e.Error.Code == "INSUFFICIENT_CREDIT" {
			return voting.Reservation{}, false, voting.ErrInsufficientCredit
		}
		return voting.Reservation{}, false, fmt.Errorf("credit-service conflict: %s", raw)
	case resp.StatusCode >= 500:
		return voting.Reservation{}, true, fmt.Errorf("credit-service status %d", resp.StatusCode)
	default:
		// 4xx other than 409: a contract bug (e.g. key reused with another amount); not retryable.
		return voting.Reservation{}, false, errors.New("credit-service rejected the request: " + string(raw))
	}
}
