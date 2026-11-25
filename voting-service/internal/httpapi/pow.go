package httpapi

import (
	"context"
	"errors"
	"net/http"

	"github.com/votee/voting-service/internal/platform/metrics"
	"github.com/votee/voting-service/internal/pow"
	"github.com/votee/voting-service/internal/voting"
)

// Proof-of-work headers on a vote request (ADR-0018).
const (
	HeaderPowChallenge = "X-Pow-Challenge"
	HeaderPowNonce     = "X-Pow-Nonce"
)

// PowGate asks for a proof of work where a vote comes from a riskier place: a hosting provider's network, or a
// network that sent more votes this minute than NetworkLimiter allows. Everyone else votes without it, so carrier NAT
// and offices are slowed down, never blocked. It is checked before the vote transaction and is never stored under
// the idempotency key.
type PowGate struct {
	Issuer         *pow.Issuer
	Guard          pow.ReplayGuard // nil: a solved challenge may be reused until it expires
	NetworkLimiter RateLimiter     // per network key and minute; nil: only hosting networks need a proof
}

// reason says why the request must carry a proof, or "" if it need not. Signals come from SignalSource; without
// them (no signals key) the gate has nothing to judge by.
func (g *PowGate) reason(ctx context.Context, s *voting.RequestSignals) string {
	switch {
	case s == nil:
		return ""
	case s.HostingNetwork:
		return "hosting"
	case g.NetworkLimiter != nil && s.NetworkKey != "":
		allowed, _, err := g.NetworkLimiter.Allow(ctx, "net:"+s.NetworkKey)
		if err == nil && !allowed { // fail open: the limiter protects capacity, not correctness
			return "busy_network"
		}
	}
	return ""
}

// check verifies the proof of a request; the error code is empty when it passes.
func (g *PowGate) check(ctx context.Context, r *http.Request) (outcome string, err error) {
	id, exp, err := g.Issuer.Verify(r.Header.Get(HeaderPowChallenge), r.Header.Get(HeaderPowNonce))
	if err != nil {
		if r.Header.Get(HeaderPowChallenge) == "" {
			return "missing", err
		}
		return "invalid", err
	}
	if g.Guard != nil {
		first, gerr := g.Guard.FirstUse(ctx, id, exp)
		if gerr == nil && !first {
			return "replayed", pow.ErrReplayed
		}
		// A guard error fails open: without Redis a challenge could be reused until it expires.
	}
	return "accepted", nil
}

// requireProof answers 428 POW_REQUIRED with a fresh challenge and returns false when the request needs a proof it
// does not carry.
func (h *handlers) requireProof(w http.ResponseWriter, r *http.Request, s *voting.RequestSignals) bool {
	g := h.deps.Pow
	if g == nil {
		return true
	}
	reason := g.reason(r.Context(), s)
	if reason == "" {
		return true
	}
	outcome, err := g.check(r.Context(), r)
	metrics.PowRequests.WithLabelValues(reason, outcome).Inc()
	if err == nil {
		return true
	}
	msg := "this request must carry a proof of work: solve the challenge and resend with X-Pow-Challenge and X-Pow-Nonce"
	if !errors.Is(err, pow.ErrMalformed) || r.Header.Get(HeaderPowChallenge) != "" {
		msg = err.Error() + "; solve the new challenge and resend"
	}
	writeJSON(w, http.StatusPreconditionRequired, map[string]any{
		"error": errorDetail{Code: "POW_REQUIRED", Message: msg}, "pow": g.Issuer.Issue()})
	return false
}

// powChallenge answers GET /v1/pow/challenge with a fresh challenge (no token needed).
func (h *handlers) powChallenge(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, h.deps.Pow.Issuer.Issue())
}
