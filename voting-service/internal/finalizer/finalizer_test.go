package finalizer

import (
	"encoding/json"
	"testing"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
)

func TestDecode(t *testing.T) {
	payload, _ := json.Marshal(events.FinalizationRequestedV1{CampaignID: uuid.New(), SnapshotVersion: 7})
	env := func(eventType string) []byte {
		b, _ := json.Marshal(events.Envelope{EventID: uuid.New(), EventType: eventType, SchemaVersion: 1, Payload: payload})
		return b
	}
	req, ok, err := Decode(env(events.TypeFinalizationRequested))
	if err != nil || !ok || req.SnapshotVersion != 7 {
		t.Fatalf("%+v %v %v", req, ok, err)
	}
	if _, ok, err := Decode(env(events.TypeCampaignSnapshotPublished)); ok || err != nil {
		t.Fatalf("snapshots must be skipped: %v %v", ok, err)
	}
	if _, _, err := Decode([]byte("x")); err == nil {
		t.Fatal("poison expected")
	}
}
