// Package finalizer computes final tallies when campaign-service requests finalization.
package finalizer

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"time"

	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/platform/kafka"
	"github.com/votee/voting-service/internal/voting"
)

// TallyComputer computes final tallies.
type TallyComputer interface {
	ComputeFinalTally(ctx context.Context, req events.FinalizationRequestedV1, grace time.Duration) (voting.FinalTally, bool, error)
}

// Decode extracts finalization requests; other campaign events are skipped.
func Decode(value []byte) (events.FinalizationRequestedV1, bool, error) {
	var env events.Envelope
	if err := json.Unmarshal(value, &env); err != nil {
		return events.FinalizationRequestedV1{}, false, fmt.Errorf("envelope: %w", err)
	}
	if env.EventType != events.TypeFinalizationRequested {
		return events.FinalizationRequestedV1{}, false, nil
	}
	if env.SchemaVersion != 1 {
		return events.FinalizationRequestedV1{}, false, fmt.Errorf("schema version %d not supported", env.SchemaVersion)
	}
	var req events.FinalizationRequestedV1
	if err := json.Unmarshal(env.Payload, &req); err != nil || req.SnapshotVersion < 1 {
		return events.FinalizationRequestedV1{}, false, fmt.Errorf("invalid FinalizationRequested: %v", err)
	}
	return req, true, nil
}

// NewConsumer returns a consumer that computes a final tally per request. Requests that arrive
// before campaign-sync caught up, or before the closing barrier, are retried with backoff
// (transient errors), which delays finalization but never finalizes too early.
func NewConsumer(client *kgo.Client, store TallyComputer, grace time.Duration, dlq kafka.RecordPublisher, log *slog.Logger) *kafka.BatchConsumer[events.FinalizationRequestedV1] {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	decode := func(r *kgo.Record) (events.FinalizationRequestedV1, bool, error) { return Decode(r.Value) }
	handle := func(ctx context.Context, reqs []events.FinalizationRequestedV1) error {
		for _, req := range reqs {
			t, created, err := store.ComputeFinalTally(ctx, req, grace)
			if errors.Is(err, voting.ErrCampaignNotClosed) {
				log.Error("finalization requested for an open campaign; skipping", "campaign", req.CampaignID, "error", err)
				continue
			}
			if err != nil {
				return err
			}
			log.Info("final tally", "campaign", req.CampaignID, "version", t.TallyVersion, "created", created, "checksum", t.Checksum)
		}
		return nil
	}
	return kafka.NewBatchConsumer("finalizer", client, dlq, decode, handle, log)
}
