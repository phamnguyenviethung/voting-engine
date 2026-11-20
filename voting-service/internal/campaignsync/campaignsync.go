// Package campaignsync keeps voting.campaign_snapshot in sync with campaign-service events
// (event-carried state transfer, ADR-0005).
package campaignsync

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"

	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/platform/kafka"
	"github.com/votee/voting-service/internal/voting"
)

// SnapshotApplier stores snapshots, ignoring versions that are not newer.
type SnapshotApplier interface {
	ApplyCampaignSnapshot(ctx context.Context, snap voting.CampaignSnapshot) (bool, error)
}

// Decode extracts a campaign snapshot. Other campaign event types are skipped; malformed or
// invalid snapshots are poison.
func Decode(value []byte) (voting.CampaignSnapshot, bool, error) {
	var env events.Envelope
	if err := json.Unmarshal(value, &env); err != nil {
		return voting.CampaignSnapshot{}, false, fmt.Errorf("envelope: %w", err)
	}
	if env.EventType != events.TypeCampaignSnapshotPublished {
		return voting.CampaignSnapshot{}, false, nil
	}
	if env.SchemaVersion != 1 {
		return voting.CampaignSnapshot{}, false, fmt.Errorf("%s schema version %d not supported", env.EventType, env.SchemaVersion)
	}
	var snap voting.CampaignSnapshot
	if err := json.Unmarshal(env.Payload, &snap); err != nil {
		return voting.CampaignSnapshot{}, false, fmt.Errorf("payload: %w", err)
	}
	if err := snap.Validate(); err != nil {
		return voting.CampaignSnapshot{}, false, fmt.Errorf("invalid snapshot: %w", err)
	}
	return snap, true, nil
}

// NewConsumer returns an at-least-once consumer applying snapshots in partition order
// (partition key: campaign_id). Duplicates and stale versions are ignored by the applier.
func NewConsumer(client *kgo.Client, applier SnapshotApplier, dlq kafka.RecordPublisher, log *slog.Logger) *kafka.BatchConsumer[voting.CampaignSnapshot] {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	decode := func(r *kgo.Record) (voting.CampaignSnapshot, bool, error) { return Decode(r.Value) }
	apply := func(ctx context.Context, snaps []voting.CampaignSnapshot) error {
		for _, s := range snaps {
			applied, err := applier.ApplyCampaignSnapshot(ctx, s)
			if err != nil {
				return err
			}
			log.Info("campaign snapshot", "campaign", s.CampaignID, "version", s.SnapshotVersion,
				"status", s.Status, "applied", applied)
		}
		return nil
	}
	return kafka.NewBatchConsumer("campaign-sync", client, dlq, decode, apply, log)
}
