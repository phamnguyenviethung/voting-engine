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
	guard    *guard
}

// New returns a client for credit-service at baseURL. Each call is bounded by perTry and
// retried up to attempts times; retries are safe because reservations are idempotent by key.
//
// The client also limits what a failing credit-service can cost voting-api: see guard. Defaults: 128 reservations in
// flight, the breaker opens after 5 failed calls in a row and stays open for 10 s; WithLimits changes them.
func New(baseURL, internalToken string, perTry time.Duration, attempts int) *Client {
	return &Client{baseURL: baseURL, token: internalToken, http: &http.Client{Timeout: perTry}, attempts: max(attempts, 1),
		guard: newGuard(128, 5, 10*time.Second)}
}

// WithLimits sets the most reservations in flight, the failed calls in a row that open the breaker, and how long it
// stays open.
func (c *Client) WithLimits(maxInFlight, failureThreshold int, openFor time.Duration) *Client {
	c.guard = newGuard(maxInFlight, failureThreshold, openFor)
	return c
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

// Reserve implements voting.CreditReserver. It returns voting.ErrCreditUnavailable, without calling credit-service,
// while the breaker is open or too many reservations are in flight.
func (c *Client) Reserve(ctx context.Context, req voting.ReservationRequest) (voting.Reservation, error) {
	done, ok := c.guard.acquire()
	if !ok {
		return voting.Reservation{}, voting.ErrCreditUnavailable
	}
	res, err := c.reserve(ctx, req)
	done(healthOf(ctx, err))
	return res, err
}

// healthOf says what a finished call tells about credit-service. An answer such as insufficient credit or a rejection
// means it works; a caller that gave up (ctx) says nothing.
func healthOf(ctx context.Context, err error) outcome {
	switch {
	case err == nil || errors.Is(err, voting.ErrInsufficientCredit) || isRejection(err):
		return outcomeWorking
	case ctx.Err() != nil:
		return outcomeUnknown
	}
	return outcomeFailed
}

// rejectionError marks an answer from credit-service that is not retryable and not a sign of an outage (a 409 other
// than insufficient credit, or another 4xx).
type rejectionError struct{ error }

func (e rejectionError) Unwrap() error { return e.error }

func isRejection(err error) bool {
	var r rejectionError
	return errors.As(err, &r)
}

func (c *Client) reserve(ctx context.Context, req voting.ReservationRequest) (voting.Reservation, error) {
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
		return voting.Reservation{}, false, rejectionError{fmt.Errorf("credit-service conflict: %s", raw)}
	case resp.StatusCode >= 500:
		return voting.Reservation{}, true, fmt.Errorf("credit-service status %d", resp.StatusCode)
	default:
		// 4xx other than 409: a contract bug (e.g. key reused with another amount); not retryable.
		return voting.Reservation{}, false, rejectionError{errors.New("credit-service rejected the request: " + string(raw))}
	}
}
