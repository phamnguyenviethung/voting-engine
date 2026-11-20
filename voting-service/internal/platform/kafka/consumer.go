package kafka

import (
	"context"
	"errors"
	"log/slog"
	"strconv"
	"time"

	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/platform/metrics"
)

// ConsumerGroupOpts returns the client options BatchConsumer requires. Offsets are committed
// manually after side effects, and rebalances are blocked while a polled batch is processed so
// offsets are never committed for partitions that moved to another member mid-batch.
func ConsumerGroupOpts(group string, topics ...string) []kgo.Opt {
	return []kgo.Opt{
		kgo.ConsumerGroup(group),
		kgo.ConsumeTopics(topics...),
		kgo.DisableAutoCommit(),
		kgo.BlockRebalanceOnPoll(),
		kgo.ConsumeResetOffset(kgo.NewOffset().AtStart()),
		// A crashed member keeps its partitions until the session times out (franz-go default
		// 45 s, measured in the chaos drill). 15 s shortens that lag; graceful shutdown leaves
		// the group immediately regardless.
		kgo.SessionTimeout(15 * time.Second),
	}
}

// RecordPublisher writes records (used for dead letters).
type RecordPublisher interface {
	Publish(ctx context.Context, records ...*kgo.Record) error
}

// Decoder converts a record into a message. ok=false skips the record; an error marks it as
// poison: it is sent to the dead-letter topic and never retried.
type Decoder[T any] func(r *kgo.Record) (msg T, ok bool, err error)

// Handler applies a batch of decoded messages. It must be idempotent. Errors are treated as
// transient and retried with backoff until they succeed.
type Handler[T any] func(ctx context.Context, msgs []T) error

// BatchConsumer implements at-least-once consumption: poll → decode → dead-letter poison →
// apply → commit offsets.
type BatchConsumer[T any] struct {
	name    string
	client  *kgo.Client
	dlq     RecordPublisher
	decode  Decoder[T]
	handle  Handler[T]
	log     *slog.Logger
	maxPoll int
}

// NewBatchConsumer creates a consumer; client must be built with ConsumerGroupOpts. name labels
// its metrics.
func NewBatchConsumer[T any](name string, client *kgo.Client, dlq RecordPublisher, decode Decoder[T], handle Handler[T], log *slog.Logger) *BatchConsumer[T] {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	return &BatchConsumer[T]{name: name, client: client, dlq: dlq, decode: decode, handle: handle, log: log.With("consumer", name), maxPoll: 1000}
}

// Run consumes until ctx is cancelled.
func (c *BatchConsumer[T]) Run(ctx context.Context) error {
	for {
		if err := c.pollOnce(ctx); err != nil {
			return err
		}
	}
}

func (c *BatchConsumer[T]) pollOnce(ctx context.Context) error {
	fetches := c.client.PollRecords(ctx, c.maxPoll)
	defer c.client.AllowRebalance()
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if fetches.IsClientClosed() {
		return errors.New("kafka client closed")
	}
	fetches.EachError(func(topic string, partition int32, err error) {
		c.log.Error("fetch error", "topic", topic, "partition", partition, "error", err)
	})
	records := fetches.Records()
	if len(records) == 0 {
		return nil
	}

	msgs := make([]T, 0, len(records))
	var poison []*kgo.Record
	skipped := 0
	for _, r := range records {
		m, ok, err := c.decode(r)
		switch {
		case err != nil:
			c.log.Warn("poison record sent to DLQ", "topic", r.Topic, "partition", r.Partition, "offset", r.Offset, "error", err)
			poison = append(poison, DeadLetter(r, err))
		case ok:
			msgs = append(msgs, m)
		default:
			skipped++
		}
	}
	metrics.ConsumerRecords.WithLabelValues(c.name, "poison").Add(float64(len(poison)))
	metrics.ConsumerRecords.WithLabelValues(c.name, "skipped").Add(float64(skipped))

	// Transient failures are retried forever: skipping would lose data; the partition lags
	// until the dependency recovers.
	if len(poison) > 0 {
		if err := Retry(ctx, c.log, "publish to DLQ", func() error { return c.dlq.Publish(ctx, poison...) }); err != nil {
			return err
		}
	}
	if len(msgs) > 0 {
		if err := Retry(ctx, c.log, "handle batch", func() error {
			err := c.handle(ctx, msgs)
			if err != nil {
				metrics.ConsumerRetries.WithLabelValues(c.name).Inc()
			}
			return err
		}); err != nil {
			return err
		}
		metrics.ConsumerRecords.WithLabelValues(c.name, "handled").Add(float64(len(msgs)))
	}
	if err := c.client.CommitRecords(ctx, records...); err != nil {
		// Not fatal: the batch is redelivered and handled idempotently.
		c.log.Error("commit offsets failed", "error", err)
	}
	return nil
}

// DeadLetter copies r to its DLQ topic with the failure cause and origin as headers.
func DeadLetter(r *kgo.Record, cause error) *kgo.Record {
	headers := append([]kgo.RecordHeader{}, r.Headers...)
	headers = append(headers,
		kgo.RecordHeader{Key: "dlq_error", Value: []byte(cause.Error())},
		kgo.RecordHeader{Key: "dlq_original_topic", Value: []byte(r.Topic)},
		kgo.RecordHeader{Key: "dlq_original_partition", Value: []byte(strconv.Itoa(int(r.Partition)))},
		kgo.RecordHeader{Key: "dlq_original_offset", Value: []byte(strconv.FormatInt(r.Offset, 10))},
	)
	return &kgo.Record{Topic: r.Topic + DLQSuffix, Key: r.Key, Value: r.Value, Headers: headers}
}

// Retry calls fn with exponential backoff (100ms … 10s) until it succeeds or ctx ends.
func Retry(ctx context.Context, log *slog.Logger, what string, fn func() error) error {
	backoff := 100 * time.Millisecond
	for {
		err := fn()
		if err == nil {
			return nil
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		log.Warn(what+" failed, retrying", "error", err, "retry_in", backoff)
		t := time.NewTimer(backoff)
		select {
		case <-ctx.Done():
			t.Stop()
			return ctx.Err()
		case <-t.C:
		}
		backoff = min(backoff*2, 10*time.Second)
	}
}
