package campaignsync

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
)

func envelope(t *testing.T, eventType string, version int, payload any) []byte {
	t.Helper()
	p, _ := json.Marshal(payload)
	b, _ := json.Marshal(events.Envelope{EventID: uuid.New(), EventType: eventType, SchemaVersion: version, Payload: p})
	return b
}

func TestDecode(t *testing.T) {
	now := time.Now().UTC()
	// Extra fields (e.g. a campaign name) are tolerated for forward compatibility.
	payload := map[string]any{
		"campaign_id": uuid.New(), "name": "Best Song", "status": "ACTIVE",
		"starts_at": now, "ends_at": now.Add(time.Hour), "timezone": "UTC",
		"snapshot_version": 3, "rule_set_version": 1,
		"rules":      map[string]any{"free_votes_per_period": 5, "quota_period": "DAY", "max_votes_per_request": 1, "free_vote_points": 1},
		"candidates": []map[string]any{{"candidate_id": uuid.New(), "status": "ACTIVE"}},
	}
	snap, ok, err := Decode(envelope(t, events.TypeCampaignSnapshotPublished, 1, payload))
	if err != nil || !ok || snap.SnapshotVersion != 3 || snap.Status != voting.CampaignActive || len(snap.Candidates) != 1 {
		t.Fatalf("valid: %+v %v %v", snap, ok, err)
	}
	if _, ok, err := Decode(envelope(t, events.TypeFinalizationRequested, 1, payload)); ok || err != nil {
		t.Fatalf("other type must be skipped: ok=%v err=%v", ok, err)
	}
	payload["ends_at"] = now.Add(-time.Hour)
	if _, _, err := Decode(envelope(t, events.TypeCampaignSnapshotPublished, 1, payload)); err == nil {
		t.Fatal("invalid snapshot must be poison")
	}
	if _, _, err := Decode([]byte("{")); err == nil {
		t.Fatal("malformed envelope must be poison")
	}
}
