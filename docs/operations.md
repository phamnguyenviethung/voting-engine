# Votee — Operations

## Processes

| Process | Command | Port | Scales |
|---|---|---|---|
| voting-api | `bin/voting-api` | `:8080` public, `127.0.0.1:8090` internal + `/metrics` | horizontally |
| outbox relay | `voting-worker outbox-relay` | `VOTEE_METRICS_ADDR` | several (SKIP LOCKED) |
| ranking projector | `voting-worker ranking-projector` | idem | ≤ partitions (6) |
| campaign sync | `voting-worker campaign-sync` | idem | ≤ partitions |
| finalizer | `voting-worker finalizer` | idem | ≤ partitions |
| attempt sweeper | `voting-worker attempt-sweeper` | idem | several (SKIP LOCKED) |
| idempotency cleanup | `voting-worker idempotency-cleanup` | idem | one is enough |
| campaign-service | `java -jar campaign-service.jar` | `:8081` (`/actuator/prometheus`) | several (scheduler uses SKIP LOCKED) |
| credit-service | `java -jar credit-service.jar` | `:8082` | several |
| identity-service | `java -jar identity-service.jar` | `:8083` | several (signing keys live in the database) |
| payment-service | `java -jar payment-service.jar` | `:8084` | several (webhooks dedupe in the database; reconciliation is idempotent) |

Start order: `make infra-up`, `make migrate`, `make kafka-topics`, the Spring services (Flyway
migrates their schemas), then voting-api and workers. Every process tolerates its dependencies
starting later. The Spring jars need Java 25.

Key configuration (Go, environment): `VOTEE_DATABASE_URL`, `VOTEE_KAFKA_BROKERS`,
`VOTEE_REDIS_ADDR`, `VOTEE_CREDIT_URL` (empty disables paid votes), `VOTEE_RATE_LIMIT_PER_SEC`
(0 disables), `VOTEE_ATTEMPT_ABANDON_AFTER` (default 2m), `VOTEE_FINALIZATION_GRACE`
(default 10s, must exceed 5s), `VOTEE_INTERNAL_API_ENABLED` (development snapshot seeding).

## Metrics

| Metric | Meaning | Alert idea |
|---|---|---|
| `votee_votes_total{vote_type,outcome,code,replayed}` | vote outcomes | spike in `outcome="ERROR"` |
| `votee_http_request_duration_seconds` | latency by route | p99 > 250 ms |
| `votee_outbox_lag_seconds` | age of oldest unpublished event | > 30 s |
| `votee_consumer_records_total{consumer,result}` | handled / skipped / poison | any `poison` |
| `votee_consumer_retries_total{consumer}` | transient failures | sustained increase |
| `votee_ranking_entries_total{result}` | applied / duplicate | — |
| `votee_paid_attempts_abandoned_total` | sweeper abandonments | > 0 means credit-service or voting-api trouble |
| `votee_rate_limited_total`, `votee_rate_limiter_errors_total` | rate limiting | limiter errors > 0 (Redis down, failing open) |

Kafka consumer lag per group is visible with `kafka-consumer-groups.sh --describe --group <g>`.

## Runbooks

**Live ranking is stale.** `voting-worker ranking-reconcile -campaign <id>`. *Unapplied entries*
means lag: check `votee_outbox_lag_seconds` (relay) and consumer lag (projector). *Drift* means
the projection is wrong: `voting-worker ranking-rebuild -campaign <id>` (safe while projectors
run; replays afterwards change nothing).

**Redis lost data or was down.** Nothing to do for correctness: reads fall back to PostgreSQL and
re-warm the cache. To warm everything at once: `voting-worker ranking-cache-warm -all`. While
Redis is down the rate limiter fails open.

**Messages in a `.dlq` topic.** These are poison records (malformed or unsupported schema
version); headers `dlq_error`, `dlq_original_*` (Go) or `kafka_dlt-*` (Spring) explain why.
Fix the producer or add support, then re-publish the records to the original topic; consumers
are idempotent. For the projection a rebuild is an alternative to re-publishing.

**Outbox lag grows.** Relay down or Kafka unavailable. Rows stay unpublished and nothing is lost;
restart the relay. Several relays may run at once.

**Paid votes return 503.** credit-service unreachable. Attempts stay pending; clients retrying
with the same key resume them. After 2 min the sweeper abandons them and requests release.

**Reservations stay RESERVED.** The expiry job asks Voting Core every 30 s and never releases
without a definitive answer. Check that credit-service reaches voting-api's internal listener
(`votee.credit.voting-internal-url`).

**Campaign stuck in FINALIZING.** The finalizer retries while Voting Core's snapshot is older than
the request or the barrier has not passed. Check campaign-sync (consumer lag) and the finalizer
logs.

**Correcting a fraudulent vote.** `POST 127.0.0.1:8090/internal/v1/votes/{vote_id}/invalidate
{"reason": "..."}`. Idempotent. A finalized campaign gets a new tally version automatically;
earlier versions remain for audit.

## Recovery drill (verified)

See [`performance.md`](performance.md#scenario-3--chaos-while-voting): `kill -9` of the projector
and the relay and a Redis outage during load lost nothing, the vote API was unaffected, and the
projection and cache converged to the ledger.
