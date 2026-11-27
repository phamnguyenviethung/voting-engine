package ingest

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/events"
)

func envelope(t *testing.T, eventType string, version int, payload any) []byte {
	t.Helper()
	raw, _ := json.Marshal(payload)
	b, err := json.Marshal(events.Envelope{EventID: uuid.New(), EventType: eventType, SchemaVersion: version,
		AggregateID: "x", OccurredAt: time.Now(), Payload: raw})
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func TestDecode(t *testing.T) {
	ok := events.VoteSignalsRecordedV1{VoteID: uuid.New(), CampaignID: uuid.New(), CandidateID: uuid.New(), ActorID: "a",
		ActorType: "ACCOUNT", VoteType: "FREE", VoteCount: 1, Points: 1, AcceptedAt: time.Now().UTC(), UserAgentFamily: "chrome"}
	if v, keep, err := Decode(envelope(t, events.TypeVoteSignalsRecorded, 1, ok)); err != nil || !keep || v.VoteID != ok.VoteID {
		t.Fatalf("valid signals: %v %v", keep, err)
	}
	if _, keep, err := Decode(envelope(t, events.TypeVoteAccepted, 1, ok)); err != nil || keep {
		t.Fatal("other event types are skipped")
	}
	if _, _, err := Decode(envelope(t, events.TypeVoteSignalsRecorded, 2, ok)); err == nil {
		t.Fatal("an unknown schema version is poison")
	}
	if _, _, err := Decode(envelope(t, events.TypeVoteSignalsRecorded, 1, events.VoteSignalsRecordedV1{})); err == nil {
		t.Fatal("signals without a vote are poison")
	}
	if _, _, err := Decode([]byte("{")); err == nil {
		t.Fatal("malformed JSON is poison")
	}
}
