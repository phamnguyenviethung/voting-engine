// Command voting-worker runs Voting Core background workers. Each worker is a subcommand so it
// can be deployed, scaled and restarted independently.
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log/slog"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/redis/go-redis/v9"

	"github.com/votee/voting-service/internal/campaignsync"
	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/finalizer"
	"github.com/votee/voting-service/internal/integrity"
	"github.com/votee/voting-service/internal/integrity/ingest"
	"github.com/votee/voting-service/internal/integrity/integritystore"
	"github.com/votee/voting-service/internal/outbox"
	"github.com/votee/voting-service/internal/platform/config"
	"github.com/votee/voting-service/internal/platform/kafka"
	"github.com/votee/voting-service/internal/platform/metrics"
	"github.com/votee/voting-service/internal/platform/postgres"
	"github.com/votee/voting-service/internal/ranking"
	"github.com/votee/voting-service/internal/voting/app"
	"github.com/votee/voting-service/internal/voting/pgstore"
)

const usage = `usage: voting-worker <worker> [flags]

Long-running workers:
  outbox-relay          publish voting.outbox_event rows to Kafka (-batch, -poll)
  ranking-projector     consume vote events into ranking.candidate_tally (-group)
  campaign-sync         apply campaign snapshots from campaign-service (-group)
  attempt-sweeper       abandon stale paid vote attempts and release their credit (-interval)
  finalizer             compute final tallies on FinalizationRequested (-group)
  idempotency-cleanup   delete expired idempotency records (-once, -interval, -batch)
  outbox-cleanup        delete outbox rows published long ago (-once, -interval, -batch, -retention)
  integrity-ingest      store vote request signals for fraud review (-group)
  integrity-scan        run fraud detectors, open review cases, purge old signals (-interval, -lookback, -retention, -campaign, -once)

Operations:
  kafka-topics          create Votee topics and their DLQs (-partitions)
  ranking-rebuild       rebuild the projection from the ledger (-campaign ID | -all)
  ranking-reconcile     compare the projection with the ledger (-campaign ID | -all); exit 1 on drift
  ranking-cache-warm    copy the projection into Redis (-campaign ID | -all)
`

func main() {
	if len(os.Args) < 2 {
		fmt.Fprint(os.Stderr, usage)
		os.Exit(2)
	}
	logger := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	workers := map[string]func(context.Context, *slog.Logger, config.Config, []string) error{
		"outbox-relay":        runOutboxRelay,
		"ranking-projector":   runRankingProjector,
		"campaign-sync":       runCampaignSync,
		"attempt-sweeper":     runAttemptSweeper,
		"finalizer":           runFinalizer,
		"ranking-cache-warm":  runRankingCacheWarm,
		"idempotency-cleanup": runIdempotencyCleanup,
		"outbox-cleanup":      runOutboxCleanup,
		"kafka-topics":        runKafkaTopics,
		"ranking-rebuild":     runRankingRebuild,
		"ranking-reconcile":   runRankingReconcile,
		"integrity-ingest":    runIntegrityIngest,
		"integrity-scan":      runIntegrityScan,
	}
	run, ok := workers[os.Args[1]]
	if !ok {
		fmt.Fprintf(os.Stderr, "unknown worker %q\n\n%s", os.Args[1], usage)
		os.Exit(2)
	}
	cfg, err := config.Load()
	if err != nil {
		logger.Error("invalid configuration", "error", err)
		os.Exit(2)
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	// Each long-running worker can expose /metrics, e.g. VOTEE_METRICS_ADDR=:9101.
	metrics.Serve(os.Getenv("VOTEE_METRICS_ADDR"))

	if err := run(ctx, logger, cfg, os.Args[2:]); err != nil && !errors.Is(err, context.Canceled) {
		logger.Error("worker stopped", "worker", os.Args[1], "error", err)
		os.Exit(1)
	}
}

func openPool(ctx context.Context, cfg config.Config, name string, maxConns int32, txTimeout string) (*pgxpool.Pool, error) {
	return postgres.NewPoolWithTimeout(ctx, cfg.WorkerDatabaseURL, "voting-worker-"+name, maxConns, txTimeout)
}

func runOutboxRelay(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("outbox-relay", flag.ExitOnError)
	batch := fs.Int("batch", 500, "rows per transaction")
	poll := fs.Duration("poll", 200*time.Millisecond, "wait when the outbox is empty")
	_ = fs.Parse(args)

	// The relay holds row locks while producing; allow more than the vote transaction timeout.
	pool, err := openPool(ctx, cfg, "outbox-relay", 4, "30s")
	if err != nil {
		return err
	}
	defer pool.Close()
	client, err := kafka.NewClient(cfg.KafkaBrokers, kafkaSecurity(cfg))
	if err != nil {
		return err
	}
	defer client.Close()

	relay := outbox.NewRelay(pool, kafka.NewPublisher(client), outboxRoutes(cfg), *batch, log)
	log.Info("outbox relay started", "topic", cfg.TopicVoteEvents)
	return relay.Run(ctx, *poll)
}

func runRankingProjector(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("ranking-projector", flag.ExitOnError)
	group := fs.String("group", "votee-ranking-projector", "consumer group")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "ranking-projector", 4, postgres.TransactionTimeout)
	if err != nil {
		return err
	}
	defer pool.Close()
	client, err := kafka.NewClient(cfg.KafkaBrokers, kafkaSecurity(cfg), kafka.ConsumerGroupOpts(*group, cfg.TopicVoteEvents)...)
	if err != nil {
		return err
	}
	defer client.Close()

	rdb := newRedis(cfg)
	defer rdb.Close()
	projector := ranking.NewProjector(pool, ranking.WithCache(ranking.NewRedisCache(rdb, cfg.RedisPrefix), log))
	log.Info("ranking projector started", "group", *group, "topic", cfg.TopicVoteEvents)
	return ranking.NewConsumer(client, projector, kafka.NewPublisher(client), log).Run(ctx)
}

// outboxRoutes maps every event type Voting Core writes to its topic.
func outboxRoutes(cfg config.Config) map[string]string {
	return map[string]string{
		events.TypeVoteAccepted:           cfg.TopicVoteEvents,
		events.TypeVoteInvalidated:        cfg.TopicVoteEvents,
		events.TypeCreditReleaseRequested: cfg.TopicVoteEvents,
		events.TypeFinalTallyComputed:     cfg.TopicTally,
		events.TypeReviewCleared:          cfg.TopicTally,
		events.TypeVoteSignalsRecorded:    cfg.TopicVoteSignals,
	}
}

func runCampaignSync(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("campaign-sync", flag.ExitOnError)
	group := fs.String("group", "votee-voting-campaign-sync", "consumer group")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "campaign-sync", 2, postgres.TransactionTimeout)
	if err != nil {
		return err
	}
	defer pool.Close()
	client, err := kafka.NewClient(cfg.KafkaBrokers, kafkaSecurity(cfg), kafka.ConsumerGroupOpts(*group, cfg.TopicCampaign)...)
	if err != nil {
		return err
	}
	defer client.Close()
	log.Info("campaign sync started", "group", *group, "topic", cfg.TopicCampaign)
	return campaignsync.NewConsumer(client, pgstore.New(pool), kafka.NewPublisher(client), log).Run(ctx)
}

func runAttemptSweeper(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("attempt-sweeper", flag.ExitOnError)
	interval := fs.Duration("interval", 30*time.Second, "time between passes")
	once := fs.Bool("once", false, "run a single pass and exit")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "attempt-sweeper", 2, postgres.TransactionTimeout)
	if err != nil {
		return err
	}
	defer pool.Close()
	votes := app.New(pgstore.New(pool), nil)
	pass := func() {
		n, err := votes.SweepStaleAttempts(ctx, cfg.AbandonAfter, 100)
		if err != nil {
			log.Error("attempt sweep failed", "error", err)
			return
		}
		if n > 0 {
			metrics.AttemptsAbandoned.Add(float64(n))
			log.Warn("abandoned stale paid vote attempts", "count", n)
		}
	}
	for {
		pass()
		if *once {
			return nil
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(*interval):
		}
	}
}

func runKafkaTopics(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("kafka-topics", flag.ExitOnError)
	partitions := fs.Int("partitions", 6, "partitions per topic")
	replication := fs.Int("replication", 1, "replication factor")
	_ = fs.Parse(args)

	client, err := kafka.NewClient(cfg.KafkaBrokers, kafkaSecurity(cfg))
	if err != nil {
		return err
	}
	defer client.Close()
	var topics []string
	for _, t := range []string{cfg.TopicVoteEvents, cfg.TopicCampaign, cfg.TopicTally, cfg.TopicVoteSignals} {
		topics = append(topics, t, t+kafka.DLQSuffix)
	}
	if err := kafka.EnsureTopics(ctx, client, int32(*partitions), int16(*replication), topics...); err != nil {
		return err
	}
	log.Info("topics ready", "topics", topics)
	return nil
}

func campaignsFromFlags(ctx context.Context, p *ranking.Projector, name string, args []string) ([]uuid.UUID, error) {
	fs := flag.NewFlagSet(name, flag.ExitOnError)
	campaign := fs.String("campaign", "", "campaign ID")
	all := fs.Bool("all", false, "every campaign with ledger entries")
	_ = fs.Parse(args)
	switch {
	case *all && *campaign != "":
		return nil, errors.New("use either -campaign or -all")
	case *all:
		return p.LedgerCampaigns(ctx)
	case *campaign != "":
		id, err := uuid.Parse(*campaign)
		if err != nil {
			return nil, fmt.Errorf("invalid -campaign: %w", err)
		}
		return []uuid.UUID{id}, nil
	}
	return nil, errors.New("-campaign or -all is required")
}

func newRedis(cfg config.Config) *redis.Client {
	return redis.NewClient(&redis.Options{Addr: cfg.RedisAddr, TLSConfig: cfg.RedisTLSConfig(), DialTimeout: time.Second, ReadTimeout: time.Second, WriteTimeout: time.Second})
}

func runFinalizer(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("finalizer", flag.ExitOnError)
	group := fs.String("group", "votee-voting-finalizer", "consumer group")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "finalizer", 2, "1min")
	if err != nil {
		return err
	}
	defer pool.Close()
	client, err := kafka.NewClient(cfg.KafkaBrokers, kafkaSecurity(cfg), kafka.ConsumerGroupOpts(*group, cfg.TopicCampaign)...)
	if err != nil {
		return err
	}
	defer client.Close()
	log.Info("finalizer started", "group", *group, "topic", cfg.TopicCampaign, "grace", cfg.FinalizationGrace)
	return finalizer.NewConsumer(client, pgstore.New(pool), cfg.FinalizationGrace, kafka.NewPublisher(client), log).Run(ctx)
}

func runRankingCacheWarm(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	pool, err := openPool(ctx, cfg, "ranking-cache-warm", 2, postgres.TransactionTimeout)
	if err != nil {
		return err
	}
	defer pool.Close()
	rdb := newRedis(cfg)
	defer rdb.Close()
	p := ranking.NewProjector(pool, ranking.WithCache(ranking.NewRedisCache(rdb, cfg.RedisPrefix), log))
	campaigns, err := campaignsFromFlags(ctx, p, "ranking-cache-warm", args)
	if err != nil {
		return err
	}
	for _, c := range campaigns {
		n, err := p.WarmCache(ctx, c)
		if err != nil {
			return err
		}
		log.Info("ranking cache warmed", "campaign", c, "candidates", n)
	}
	return nil
}

func runRankingRebuild(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	pool, err := openPool(ctx, cfg, "ranking-rebuild", 2, "5min")
	if err != nil {
		return err
	}
	defer pool.Close()
	rdb := newRedis(cfg)
	defer rdb.Close()
	p := ranking.NewProjector(pool, ranking.WithCache(ranking.NewRedisCache(rdb, cfg.RedisPrefix), log))
	campaigns, err := campaignsFromFlags(ctx, p, "ranking-rebuild", args)
	if err != nil {
		return err
	}
	for _, c := range campaigns {
		res, err := p.RebuildCampaign(ctx, c)
		if err != nil {
			return err
		}
		log.Info("projection rebuilt", "campaign", c, "entries", res.Entries, "candidates", res.Candidates)
	}
	return nil
}

func runRankingReconcile(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	pool, err := openPool(ctx, cfg, "ranking-reconcile", 2, "5min")
	if err != nil {
		return err
	}
	defer pool.Close()
	p := ranking.NewProjector(pool)
	campaigns, err := campaignsFromFlags(ctx, p, "ranking-reconcile", args)
	if err != nil {
		return err
	}
	drifted := 0
	for _, c := range campaigns {
		r, err := p.Reconcile(ctx, c)
		if err != nil {
			return err
		}
		if len(r.Drifts) > 0 {
			drifted++
			for _, d := range r.Drifts {
				log.Error("projection drift", "campaign", c, "candidate", d.CandidateID,
					"projected_points", d.ProjectedPoints, "expected_points", d.ExpectedPoints,
					"projected_votes", d.ProjectedVotes, "expected_votes", d.ExpectedVotes)
			}
		}
		log.Info("reconciled", "campaign", c, "unapplied_entries", r.UnappliedEntries, "drifts", len(r.Drifts))
	}
	if drifted > 0 {
		return fmt.Errorf("%d campaign(s) drifted; run ranking-rebuild", drifted)
	}
	return nil
}

func runIdempotencyCleanup(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("idempotency-cleanup", flag.ExitOnError)
	once := fs.Bool("once", false, "run a single pass and exit")
	interval := fs.Duration("interval", 10*time.Minute, "time between passes")
	batch := fs.Int("batch", 1000, "rows deleted per transaction")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "idempotency-cleanup", 2, postgres.TransactionTimeout)
	if err != nil {
		return err
	}
	defer pool.Close()
	store := pgstore.New(pool)

	return runPeriodic(ctx, log, "idempotency cleanup", *once, *interval, func() (int64, error) {
		return store.DeleteExpiredIdempotencyRecords(ctx, *batch)
	})
}

// runOutboxCleanup deletes outbox rows the relay published more than -retention ago. Without it the table
// grows with every vote for as long as the system runs.
func runOutboxCleanup(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("outbox-cleanup", flag.ExitOnError)
	once := fs.Bool("once", false, "run a single pass and exit")
	interval := fs.Duration("interval", 10*time.Minute, "time between passes")
	batch := fs.Int("batch", 1000, "rows deleted per transaction")
	retention := fs.Duration("retention", 7*24*time.Hour, "keep rows published less than this long ago")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "outbox-cleanup", 2, postgres.TransactionTimeout)
	if err != nil {
		return err
	}
	defer pool.Close()
	store := pgstore.New(pool)

	return runPeriodic(ctx, log, "outbox cleanup", *once, *interval, func() (int64, error) {
		return store.DeletePublishedOutboxEvents(ctx, *retention, *batch)
	})
}

// runPeriodic runs pass once, or every interval until ctx ends. A failed pass is logged and retried at the next tick:
// a transient database error must not kill a maintenance worker.
func runPeriodic(ctx context.Context, log *slog.Logger, name string, once bool, interval time.Duration, pass func() (int64, error)) error {
	run := func() error {
		start := time.Now()
		n, err := pass()
		if err != nil {
			return err
		}
		log.Info(name+" pass", "deleted", n, "duration_ms", time.Since(start).Milliseconds())
		return nil
	}
	if once {
		return run()
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		if err := run(); err != nil {
			log.Error(name+" pass failed", "error", err)
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-ticker.C:
		}
	}
}

// runIntegrityIngest stores the request signals of accepted votes in the integrity schema.
func runIntegrityIngest(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("integrity-ingest", flag.ExitOnError)
	group := fs.String("group", "votee-voting-integrity-ingest", "consumer group")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "integrity-ingest", 2, postgres.TransactionTimeout)
	if err != nil {
		return err
	}
	defer pool.Close()
	client, err := kafka.NewClient(cfg.KafkaBrokers, kafkaSecurity(cfg), kafka.ConsumerGroupOpts(*group, cfg.TopicVoteSignals)...)
	if err != nil {
		return err
	}
	defer client.Close()
	log.Info("integrity ingest started", "group", *group, "topic", cfg.TopicVoteSignals)
	return ingest.NewConsumer(client, integritystore.New(pool), kafka.NewPublisher(client), log).Run(ctx)
}

// runIntegrityScan runs the detectors over every campaign that received votes within -lookback, every -interval,
// clears for certification the results whose review period has passed and that no case blocks, and purges signals older
// than -retention. Detectors only open cases; operators decide them. A campaign that fails does not stop the others.
func runIntegrityScan(ctx context.Context, log *slog.Logger, cfg config.Config, args []string) error {
	fs := flag.NewFlagSet("integrity-scan", flag.ExitOnError)
	interval := fs.Duration("interval", 5*time.Minute, "time between passes")
	lookback := fs.Duration("lookback", 48*time.Hour, "scan campaigns that received votes within this window")
	retention := fs.Duration("retention", 90*24*time.Hour, "delete signals recorded longer ago than this")
	campaign := fs.String("campaign", "", "scan only this campaign")
	once := fs.Bool("once", false, "run a single pass and exit")
	_ = fs.Parse(args)

	pool, err := openPool(ctx, cfg, "integrity-scan", 2, "1min") // a scan reads a campaign's signals in one transaction
	if err != nil {
		return err
	}
	defer pool.Close()
	store := integritystore.New(pool)
	votes := pgstore.New(pool)
	reviewer := integrity.NewReviewer(store, votes, integrity.DefaultThresholds())
	certifier := integrity.NewCertifier(store, votes, integrity.DefaultThresholds())

	pass := func() error {
		var campaigns []uuid.UUID
		var only uuid.UUID
		if *campaign != "" {
			id, err := uuid.Parse(*campaign)
			if err != nil {
				return fmt.Errorf("invalid -campaign: %w", err)
			}
			only, campaigns = id, []uuid.UUID{id}
		} else if campaigns, err = store.CampaignsWithSignalsSince(ctx, time.Now().Add(-*lookback)); err != nil {
			return err
		}
		var errs []error
		for _, id := range campaigns {
			n, err := reviewer.Scan(ctx, id)
			if err != nil {
				errs = append(errs, fmt.Errorf("scan %s: %w", id, err))
				continue
			}
			log.Info("integrity scan", "campaign", id, "open_cases_touched", n)
		}
		errs = append(errs, clearForCertification(ctx, log, certifier, only))
		purged, err := store.PurgeSignals(ctx, time.Now().Add(-*retention), 1000)
		if err != nil {
			errs = append(errs, err)
		}
		if purged > 0 {
			log.Info("integrity signals purged", "deleted", purged)
		}
		return errors.Join(errs...)
	}
	if *once {
		return pass()
	}
	ticker := time.NewTicker(*interval)
	defer ticker.Stop()
	for {
		if err := pass(); err != nil {
			log.Error("integrity scan pass failed", "error", err)
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-ticker.C:
		}
	}
}

// clearForCertification tries every campaign awaiting a review clearance, or only that one if it is set.
func clearForCertification(ctx context.Context, log *slog.Logger, certifier *integrity.Certifier, only uuid.UUID) error {
	awaiting, err := certifier.Awaiting(ctx)
	if err != nil {
		return fmt.Errorf("campaigns awaiting clearance: %w", err)
	}
	var errs []error
	blocked := 0
	for _, id := range awaiting {
		if only != uuid.Nil && id != only {
			continue
		}
		out, err := certifier.Clear(ctx, id)
		switch {
		case err != nil:
			errs = append(errs, fmt.Errorf("clear %s: %w", id, err))
		case out.BlockingCases > 0:
			blocked++
			log.Info("certification waits for review", "campaign", id, "open_cases", out.BlockingCases)
		case out.Cleared:
			if out.Unscreened {
				log.Warn("cleared without any integrity signal; is VOTEE_SIGNALS_KEY set?", "campaign", id)
			}
			log.Info("cleared for certification", "campaign", id, "tally_version", out.TallyVersion)
		}
	}
	metrics.CertificationBlocked.Set(float64(blocked))
	return errors.Join(errs...)
}

// kafkaSecurity maps the connection settings of the configuration to the Kafka client.
func kafkaSecurity(cfg config.Config) kafka.Security {
	return kafka.Security{TLS: cfg.KafkaTLS, Username: cfg.KafkaSASLUsername, Password: cfg.KafkaSASLPassword}
}
