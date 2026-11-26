package creditclient

import (
	"sync"
	"time"
)

// guard protects voting-api from a credit-service that is slow or down (ADR-0006). Every paid vote waits for a
// reservation, so without a limit a slow credit-service would hold a goroutine and a connection per paid vote until
// each one times out.
//
//   - Bulkhead: at most maxInFlight reservations run at once; the next one fails at once.
//   - Circuit breaker: after failureThreshold failed calls in a row the breaker opens and calls fail at once for
//     openFor. Then one probe call is let through; if it succeeds the breaker closes, otherwise it opens again.
//
// A failed call is one that ended in a transport error, a 5xx or an unreadable answer, after its retries. A 409 or any
// other answer from the service is a working service. Free votes never touch credit-service, so they are unaffected.
type guard struct {
	sem              chan struct{}
	failureThreshold int
	openFor          time.Duration
	now              func() time.Time

	mu        sync.Mutex
	failures  int
	openUntil time.Time
	probing   bool
}

func newGuard(maxInFlight, failureThreshold int, openFor time.Duration) *guard {
	return &guard{
		sem:              make(chan struct{}, max(maxInFlight, 1)),
		failureThreshold: max(failureThreshold, 1),
		openFor:          openFor,
		now:              time.Now,
	}
}

// outcome is what a finished call says about credit-service's health.
type outcome int

const (
	outcomeWorking outcome = iota // it answered, whatever the answer
	outcomeFailed                 // transport error, 5xx or unreadable answer, after retries
	outcomeUnknown                // says nothing: the caller gave up first
)

// acquire admits a call or reports that it must fail at once. A call that was admitted must be finished with done.
func (g *guard) acquire() (done func(outcome), ok bool) {
	select {
	case g.sem <- struct{}{}:
	default:
		return nil, false
	}
	probe, admitted := g.admit()
	if !admitted {
		<-g.sem
		return nil, false
	}
	return func(o outcome) {
		<-g.sem
		g.finish(o, probe)
	}, true
}

// admit decides about the breaker. probe is true for the single call let through while the breaker is half open.
func (g *guard) admit() (probe, admitted bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.failures < g.failureThreshold {
		return false, true // closed
	}
	if g.now().Before(g.openUntil) || g.probing {
		return false, false // open, or half open with its probe already out
	}
	g.probing = true
	return true, true
}

func (g *guard) finish(o outcome, probe bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if probe {
		g.probing = false
	}
	switch {
	case o == outcomeUnknown:
		// nothing learned: the breaker stays as it was (an open one lets the next call probe)
	case o == outcomeWorking:
		g.failures = 0
	case probe || g.failures+1 >= g.failureThreshold:
		g.failures = g.failureThreshold
		g.openUntil = g.now().Add(g.openFor)
	default:
		g.failures++
	}
}
