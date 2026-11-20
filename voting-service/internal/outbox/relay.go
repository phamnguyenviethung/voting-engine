// Package outbox publishes rows of voting.outbox_event to Kafka (ADR-0007).
//
// Guarantee: every committed outbox row is published at least once. A crash between the
// Kafka acknowledgement and marking the row as published causes a re-publication with the
// same event_id, so consumers must be idempotent.
package outbox

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/platform/metrics"
)

// Publisher produces records and returns only after all are acknowledged.
type Publisher interface {
	Publish(ctx context.Context, records ...*kgo.Record) error
}

// Relay moves outbox rows to Kafka.
type Relay struct {
	pool      *pgxpool.Pool
	publisher Publisher
	topics    map[string]string // event_type → topic
	batchSize int
	log       *slog.Logger
}

// NewRelay creates a relay. topics maps every event type that may appear in the outbox to
// its destination topic.
func NewRelay(pool *pgxpool.Pool, publisher Publisher, topics map[string]string, batchSize int, log *slog.Logger) *Relay {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	return &Relay{pool: pool, publisher: publisher, topics: topics, batchSize: batchSize, log: log}
}

type row struct {
	id            int64
	eventID       uuid.UUID
	eventType     string
	schemaVersion int
	aggregateID   string
	partitionKey  string
	payload       []byte
	occurredAt    time.Time
}

// PublishBatch publishes up to batchSize unpublished rows and reports how many were
// published. Rows are locked with SKIP LOCKED so several relays can run concurrently without
// publishing the same row at the same time. If publishing fails the transaction rolls back
// and the rows are retried later.
func (r *Relay) PublishBatch(ctx context.Context) (int, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return 0, fmt.Errorf("begin: %w", err)
	}
	defer tx.Rollback(context.WithoutCancel(ctx)) // no-op after commit

	rows, err := tx.Query(ctx, `
		SELECT id, event_id, event_type, schema_version, aggregate_id, partition_key, payload, occurred_at
		  FROM voting.outbox_event
		 WHERE published_at IS NULL
		 ORDER BY id
		 LIMIT $1
		   FOR UPDATE SKIP LOCKED`, r.batchSize)
	if err != nil {
		return 0, fmt.Errorf("select outbox rows: %w", err)
	}
	batch, err := pgx.CollectRows(rows, func(rr pgx.CollectableRow) (row, error) {
		var x row
		err := rr.Scan(&x.id, &x.eventID, &x.eventType, &x.schemaVersion, &x.aggregateID,
			&x.partitionKey, &x.payload, &x.occurredAt)
		return x, err
	})
	if err != nil {
		return 0, fmt.Errorf("scan outbox rows: %w", err)
	}
	if len(batch) == 0 {
		return 0, nil
	}

	records := make([]*kgo.Record, 0, len(batch))
	ids := make([]int64, 0, len(batch))
	for _, x := range batch {
		rec, err := r.toRecord(x)
		if err != nil {
			return 0, err
		}
		records = append(records, rec)
		ids = append(ids, x.id)
	}

	if err := r.publisher.Publish(ctx, records...); err != nil {
		return 0, fmt.Errorf("publish %d events: %w", len(records), err)
	}
	if _, err := tx.Exec(ctx, `UPDATE voting.outbox_event SET published_at = now() WHERE id = ANY($1)`, ids); err != nil {
		return 0, fmt.Errorf("mark published: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return 0, fmt.Errorf("commit: %w", err)
	}
	return len(batch), nil
}

func (r *Relay) toRecord(x row) (*kgo.Record, error) {
	topic, ok := r.topics[x.eventType]
	if !ok {
		// Fail loudly: silently skipping would lose events.
		return nil, fmt.Errorf("outbox row %d: no topic configured for event type %q", x.id, x.eventType)
	}
	value, err := json.Marshal(events.Envelope{
		EventID:       x.eventID,
		EventType:     x.eventType,
		SchemaVersion: x.schemaVersion,
		AggregateID:   x.aggregateID,
		OccurredAt:    x.occurredAt.UTC(),
		Payload:       x.payload,
	})
	if err != nil {
		return nil, fmt.Errorf("outbox row %d: marshal envelope: %w", x.id, err)
	}
	return &kgo.Record{
		Topic: topic,
		Key:   []byte(x.partitionKey),
		Value: value,
		Headers: []kgo.RecordHeader{
			{Key: events.HeaderEventID, Value: []byte(x.eventID.String())},
			{Key: events.HeaderEventType, Value: []byte(x.eventType)},
		},
	}, nil
}

// Run publishes continuously until ctx is cancelled. It drains full batches back to back and
// waits pollInterval when the outbox is empty. Errors are logged and retried with backoff.
func (r *Relay) Run(ctx context.Context, pollInterval time.Duration) error {
	backoff := pollInterval
	for {
		n, err := r.PublishBatch(ctx)
		switch {
		case ctx.Err() != nil:
			return ctx.Err()
		case err != nil:
			r.log.Error("outbox relay batch failed", "error", err, "retry_in", backoff)
			if !sleep(ctx, backoff) {
				return ctx.Err()
			}
			backoff = min(backoff*2, 30*time.Second)
			continue
		case n > 0:
			metrics.OutboxPublished.Add(float64(n))
			r.log.Debug("outbox events published", "count", n)
		}
		if lag, err := r.Lag(ctx); err == nil {
			metrics.OutboxLag.Set(lag.Seconds())
		}
		backoff = pollInterval
		if n < r.batchSize && !sleep(ctx, pollInterval) {
			return ctx.Err()
		}
	}
}

// Lag returns the age of the oldest unpublished event (zero when the outbox is drained).
func (r *Relay) Lag(ctx context.Context) (time.Duration, error) {
	var seconds float64
	err := r.pool.QueryRow(ctx, `
		SELECT coalesce(extract(epoch FROM now() - min(occurred_at)), 0)::float8
		  FROM voting.outbox_event WHERE published_at IS NULL`).Scan(&seconds)
	if err != nil {
		return 0, fmt.Errorf("outbox lag: %w", err)
	}
	return time.Duration(seconds * float64(time.Second)), nil
}

func sleep(ctx context.Context, d time.Duration) bool {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-t.C:
		return true
	}
}
