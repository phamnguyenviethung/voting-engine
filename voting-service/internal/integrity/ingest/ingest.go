// Package ingest consumes voting.VoteSignalsRecorded events into the integrity schema (ADR-0017).
package ingest

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"

	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/platform/kafka"
)

// SignalRecorder stores signals idempotently by vote id.
type SignalRecorder interface {
	RecordSignals(ctx context.Context, signals []events.VoteSignalsRecordedV1) error
}

// Decode extracts the signals of one record. Other event types are skipped; malformed records and unknown schema
// versions are poison.
func Decode(value []byte) (events.VoteSignalsRecordedV1, bool, error) {
	var env events.Envelope
	if err := json.Unmarshal(value, &env); err != nil {
		return events.VoteSignalsRecordedV1{}, false, fmt.Errorf("envelope: %w", err)
	}
	if env.EventType != events.TypeVoteSignalsRecorded {
		return events.VoteSignalsRecordedV1{}, false, nil
	}
	if env.SchemaVersion != 1 {
		return events.VoteSignalsRecordedV1{}, false, fmt.Errorf("%s schema version %d not supported", env.EventType, env.SchemaVersion)
	}
	var v events.VoteSignalsRecordedV1
	if err := json.Unmarshal(env.Payload, &v); err != nil {
		return v, false, fmt.Errorf("payload: %w", err)
	}
	if v.VoteID.String() == "00000000-0000-0000-0000-000000000000" || v.ActorID == "" {
		return v, false, fmt.Errorf("signals without vote_id or actor_id")
	}
	return v, true, nil
}

// NewConsumer returns an at-least-once consumer that stores a polled batch in one transaction.
func NewConsumer(client *kgo.Client, store SignalRecorder, dlq kafka.RecordPublisher, log *slog.Logger) *kafka.BatchConsumer[events.VoteSignalsRecordedV1] {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	decode := func(r *kgo.Record) (events.VoteSignalsRecordedV1, bool, error) { return Decode(r.Value) }
	return kafka.NewBatchConsumer("integrity-ingest", client, dlq, decode, store.RecordSignals, log)
}
