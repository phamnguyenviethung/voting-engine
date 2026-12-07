// Package metrics defines Voting Core's Prometheus metrics (docs/operations.md lists them).
package metrics

import (
	"net/http"
	"time"

	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/promauto"
	"github.com/prometheus/client_golang/prometheus/promhttp"
)

var (
	HTTPRequests = promauto.NewCounterVec(prometheus.CounterOpts{
		Name: "votee_http_requests_total", Help: "HTTP requests by route and status.",
	}, []string{"method", "route", "status"})

	HTTPDuration = promauto.NewHistogramVec(prometheus.HistogramOpts{
		Name: "votee_http_request_duration_seconds", Help: "HTTP request latency.",
		Buckets: []float64{.001, .0025, .005, .01, .025, .05, .1, .25, .5, 1, 2.5, 5},
	}, []string{"method", "route"})

	Votes = promauto.NewCounterVec(prometheus.CounterOpts{
		Name: "votee_votes_total", Help: "Vote outcomes (replayed=true for idempotent replays).",
	}, []string{"vote_type", "outcome", "code", "replayed"})

	RateLimited = promauto.NewCounter(prometheus.CounterOpts{
		Name: "votee_rate_limited_total", Help: "Vote requests rejected by the rate limiter.",
	})

	// PowRequests counts vote requests that had to prove work by reason (hosting, busy_network) and
	// outcome (missing, invalid, replayed, accepted).
	PowRequests = promauto.NewCounterVec(prometheus.CounterOpts{
		Name: "votee_pow_requests_total", Help: "Vote requests that had to carry a proof of work.",
	}, []string{"reason", "outcome"})

	RateLimiterErrors = promauto.NewCounter(prometheus.CounterOpts{
		Name: "votee_rate_limiter_errors_total", Help: "Rate limiter failures (requests were allowed).",
	})

	OutboxPublished = promauto.NewCounter(prometheus.CounterOpts{
		Name: "votee_outbox_published_total", Help: "Outbox events published to Kafka.",
	})

	OutboxLag = promauto.NewGauge(prometheus.GaugeOpts{
		Name: "votee_outbox_lag_seconds", Help: "Age of the oldest unpublished outbox event.",
	})

	ConsumerRecords = promauto.NewCounterVec(prometheus.CounterOpts{
		Name: "votee_consumer_records_total", Help: "Consumed records by result (handled, skipped, poison).",
	}, []string{"consumer", "result"})

	ConsumerRetries = promauto.NewCounterVec(prometheus.CounterOpts{
		Name: "votee_consumer_retries_total", Help: "Transient failures retried by consumers.",
	}, []string{"consumer"})

	RankingEntries = promauto.NewCounterVec(prometheus.CounterOpts{
		Name: "votee_ranking_entries_total", Help: "Ledger entries seen by the projector (applied or duplicate).",
	}, []string{"result"})

	// CertificationBlocked is how many campaigns past their review period still have open review cases, as of the
	// last integrity scan.
	CertificationBlocked = promauto.NewGauge(prometheus.GaugeOpts{
		Name: "votee_certification_blocked_campaigns", Help: "Campaigns whose certification waits for open review cases.",
	})

	AttemptsAbandoned = promauto.NewCounter(prometheus.CounterOpts{
		Name: "votee_paid_attempts_abandoned_total", Help: "Paid vote attempts abandoned by the sweeper.",
	})
)

// Handler serves /metrics.
func Handler() http.Handler { return promhttp.Handler() }

// Serve exposes /metrics on addr in the background (workers). Empty addr disables it.
func Serve(addr string) {
	if addr == "" {
		return
	}
	mux := http.NewServeMux()
	mux.Handle("GET /metrics", Handler())
	srv := &http.Server{Addr: addr, Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go func() { _ = srv.ListenAndServe() }()
}
