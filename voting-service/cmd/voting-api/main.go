// Command voting-api serves the Voting Core HTTP API: the public API and, on a separate
// listener, the internal API used by other Votee services.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/redis/go-redis/v9"
	"golang.org/x/sync/errgroup"

	"github.com/votee/voting-service/internal/asn"
	"github.com/votee/voting-service/internal/auth"
	"github.com/votee/voting-service/internal/creditclient"
	"github.com/votee/voting-service/internal/httpapi"
	"github.com/votee/voting-service/internal/integrity"
	"github.com/votee/voting-service/internal/integrity/integritystore"
	"github.com/votee/voting-service/internal/platform/config"
	"github.com/votee/voting-service/internal/platform/postgres"
	"github.com/votee/voting-service/internal/pow"
	"github.com/votee/voting-service/internal/ranking"
	"github.com/votee/voting-service/internal/ratelimit"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

func main() {
	logger := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	if err := run(logger); err != nil {
		logger.Error("voting-api stopped", "error", err)
		os.Exit(1)
	}
}

func run(logger *slog.Logger) error {
	cfg, err := config.Load()
	if err != nil {
		return err
	}
	if cfg.InternalToken == "" {
		return errors.New("VOTEE_INTERNAL_TOKEN must be set: /internal/** is closed without it")
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	pool, err := postgres.NewPool(ctx, cfg.DatabaseURL, "voting-api", cfg.DBMaxConns)
	if err != nil {
		return err
	}
	defer pool.Close()

	store := pgstore.New(pool)
	var opts []app.Option
	if cfg.CreditURL != "" {
		// 2 tries × 3 s stays far below the attempt abandon threshold.
		opts = append(opts, app.WithCredit(creditclient.New(cfg.CreditURL, cfg.InternalToken, 3*time.Second, 2).
			WithLimits(cfg.CreditMaxInFlight, cfg.CreditBreakerFailures, cfg.CreditBreakerOpen), app.DefaultReservationTTL))
	}
	votes := app.New(store, store, opts...)

	// Redis is an optimization: the API starts and serves correctly without it.
	rdb := redis.NewClient(&redis.Options{Addr: cfg.RedisAddr, TLSConfig: cfg.RedisTLSConfig(), DialTimeout: time.Second, ReadTimeout: 300 * time.Millisecond, WriteTimeout: 300 * time.Millisecond})
	defer rdb.Close()
	if err := rdb.Ping(ctx).Err(); err != nil {
		logger.Warn("redis unavailable; live ranking falls back to PostgreSQL and rate limiting fails open", "error", err)
	}
	cache := ranking.NewRedisCache(rdb, cfg.RedisPrefix)
	deps := httpapi.Deps{
		// Tokens are verified locally against identity-service's JWKS; there is no call to identity per vote.
		Auth:    auth.NewVerifier(auth.NewJWKSClient(cfg.AuthJWKSURL), cfg.AuthIssuer, cfg.AuthAudience),
		Votes:   votes,
		Ranking: ranking.NewReader(ranking.NewProjector(pool, ranking.WithCache(cache, logger)), cache),
		Final:   store,
		Frozen:  store,
		Audit:   store,
		Signals: &httpapi.SignalSource{Secret: []byte(cfg.SignalsKey), ClientIPHeader: cfg.ClientIPHeader},
		Names:   httpapi.NewCachedNames(store, 10*time.Second),
		Quota:   store,
		Ready:   store,
		Logger:  logger,
	}
	if cfg.SignalsKey == "" {
		logger.Warn("VOTEE_SIGNALS_KEY is not set: no request signals are recorded and integrity review has nothing to scan")
	}
	if cfg.ASNDatabase != "" {
		db, err := asn.LoadFile(cfg.ASNDatabase, asn.DefaultClassifier())
		if err != nil {
			return fmt.Errorf("VOTEE_ASN_DB: %w", err)
		}
		deps.Signals.ASN = db
		logger.Info("ASN database loaded", "ranges", db.Len())
	}
	if cfg.PowSecret != "" {
		gate := &httpapi.PowGate{Issuer: pow.NewIssuer([]byte(cfg.PowSecret), cfg.PowDifficulty, 2*time.Minute),
			Guard: pow.NewRedisGuard(rdb, cfg.RedisPrefix)}
		if cfg.PowNetworkVotesPerMinute > 0 {
			gate.NetworkLimiter = ratelimit.New(rdb, cfg.RedisPrefix, cfg.PowNetworkVotesPerMinute, time.Minute)
		}
		deps.Pow = gate
	}
	reviewer := integrity.NewReviewer(integritystore.New(pool), store, integrity.DefaultThresholds())
	deps.Integrity = reviewer
	deps.Corrections = store
	if cfg.RateLimitPerSecond > 0 {
		deps.Limiter = ratelimit.New(rdb, cfg.RedisPrefix, cfg.RateLimitPerSecond, time.Second)
	}
	public := httpapi.NewRouter(deps)
	internalDeps := httpapi.InternalDeps{Token: cfg.InternalToken, Attempts: votes, AbandonAfter: cfg.AbandonAfter,
		Integrity: reviewer, Logger: logger}
	if cfg.InternalAPIEnabled {
		internalDeps.Snapshots = store
		logger.Warn("development snapshot seeding endpoint enabled")
	}

	servers := []*http.Server{
		{Addr: cfg.HTTPAddr, Handler: public, ReadHeaderTimeout: 5 * time.Second},
		{Addr: cfg.InternalHTTPAddr, Handler: httpapi.NewInternalRouter(internalDeps), ReadHeaderTimeout: 5 * time.Second},
	}
	g, gctx := errgroup.WithContext(ctx)
	for _, srv := range servers {
		g.Go(func() error {
			logger.Info("listening", "addr", srv.Addr)
			if err := srv.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
				return err
			}
			return nil
		})
	}
	g.Go(func() error {
		<-gctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), cfg.ShutdownTimeout)
		defer cancel()
		logger.Info("voting-api shutting down")
		for _, srv := range servers {
			_ = srv.Shutdown(shutdownCtx)
		}
		return nil
	})
	return g.Wait()
}
