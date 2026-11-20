package ranking

import (
	"context"
	"log/slog"

	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/platform/kafka"
)

// NewConsumer returns an at-least-once consumer that feeds vote events into the projector.
// client must be built with kafka.ConsumerGroupOpts.
func NewConsumer(client *kgo.Client, projector *Projector, dlq kafka.RecordPublisher, log *slog.Logger) *kafka.BatchConsumer[Entry] {
	decode := func(r *kgo.Record) (Entry, bool, error) { return Decode(r.Value) }
	apply := func(ctx context.Context, entries []Entry) error {
		_, err := projector.Apply(ctx, entries)
		return err
	}
	return kafka.NewBatchConsumer("ranking-projector", client, dlq, decode, apply, log)
}
