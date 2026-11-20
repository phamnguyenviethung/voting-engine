package outbox_test

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"testing"

	"github.com/google/uuid"
	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/outbox"
	"github.com/votee/voting-service/internal/platform/testfixture"
)

// recorder is an in-memory Publisher that can fail after "producing", like a relay that
// crashes between the Kafka acknowledgement and marking rows as published.
type recorder struct {
	mu         sync.Mutex
	records    []*kgo.Record
	failAfter  bool
	failBefore bool
}

func (r *recorder) Publish(_ context.Context, records ...*kgo.Record) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.failBefore {
		return errors.New("broker unavailable")
	}
	r.records = append(r.records, records...)
	if r.failAfter {
		return errors.New("crash after produce")
	}
	return nil
}

func (r *recorder) eventIDs() map[string]int {
	r.mu.Lock()
	defer r.mu.Unlock()
	ids := map[string]int{}
	for _, rec := range r.records {
		var env events.Envelope
		_ = json.Unmarshal(rec.Value, &env)
		ids[env.EventID.String()]++
	}
	return ids
}

const topic = "test.vote-events"

var topics = map[string]string{events.TypeVoteAccepted: topic}

// drain publishes until the outbox is empty. Other test packages share no database, but tests
// in this package do, so counts are taken relative to unpublished rows of this campaign.
func drain(t *testing.T, relay *outbox.Relay) {
	t.Helper()
	for {
		n, err := relay.PublishBatch(context.Background())
		if err != nil {
			t.Fatal(err)
		}
		if n == 0 {
			return
		}
	}
}

func unpublished(t *testing.T, campaignID uuid.UUID) int {
	t.Helper()
	var n int
	if err := testPool.QueryRow(context.Background(), `SELECT count(*) FROM voting.outbox_event
		WHERE published_at IS NULL AND payload->>'campaign_id' = $1::text`, campaignID).Scan(&n); err != nil {
		t.Fatal(err)
	}
	return n
}

func TestRelayPublishesEnvelopesOnce(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 2)
	vote := c.Cast(t, "alice", 1, 3)
	c.CastMany(t, 11)

	pub := &recorder{}
	relay := outbox.NewRelay(testPool, pub, topics, 5, nil) // several batches
	drain(t, relay)
	drain(t, relay) // nothing left: no re-publication

	if unpublished(t, c.ID) != 0 {
		t.Fatal("rows left unpublished")
	}
	ids := pub.eventIDs()
	for id, n := range ids {
		if n != 1 {
			t.Fatalf("event %s published %d times", id, n)
		}
	}

	var found bool
	for _, rec := range pub.records {
		var env events.Envelope
		if err := json.Unmarshal(rec.Value, &env); err != nil {
			t.Fatal(err)
		}
		if env.AggregateID != vote.VoteID.String() {
			continue
		}
		found = true
		var p events.VoteAcceptedV1
		if err := json.Unmarshal(env.Payload, &p); err != nil {
			t.Fatal(err)
		}
		if rec.Topic != topic || string(rec.Key) != vote.CandidateID.String() ||
			env.EventType != events.TypeVoteAccepted || env.SchemaVersion != 1 ||
			p.VoteCount != 3 || p.LedgerEntryID == 0 {
			t.Fatalf("unexpected record %s / %+v / %+v", rec.Topic, env, p)
		}
		if len(rec.Headers) != 2 || string(rec.Headers[0].Value) != env.EventID.String() {
			t.Fatalf("headers = %+v", rec.Headers)
		}
	}
	if !found {
		t.Fatal("event for the vote not published")
	}
}

func TestPublishFailureLeavesRowsForRetry(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 1)
	c.CastMany(t, 4)

	down := &recorder{failBefore: true}
	if _, err := outbox.NewRelay(testPool, down, topics, 100, nil).PublishBatch(context.Background()); err == nil {
		t.Fatal("want error when broker is down")
	}
	if unpublished(t, c.ID) != 4 {
		t.Fatal("rows must stay unpublished after a failed publish")
	}

	// Crash after the broker acknowledged: rows are re-published → duplicates downstream.
	crashing := &recorder{failAfter: true}
	if _, err := outbox.NewRelay(testPool, crashing, topics, 100, nil).PublishBatch(context.Background()); err == nil {
		t.Fatal("want error")
	}
	healthy := &recorder{}
	drain(t, outbox.NewRelay(testPool, healthy, topics, 100, nil))
	if unpublished(t, c.ID) != 0 {
		t.Fatal("rows left unpublished")
	}
	for id := range crashing.eventIDs() {
		if healthy.eventIDs()[id] != 1 {
			t.Fatalf("event %s produced before the crash was not re-published", id)
		}
	}
}

func TestConcurrentRelaysDoNotPublishTheSameRow(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 3)
	c.CastMany(t, 120)

	pub := &recorder{}
	var wg sync.WaitGroup
	for range 4 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			relay := outbox.NewRelay(testPool, pub, topics, 7, nil)
			for {
				n, err := relay.PublishBatch(context.Background())
				if err != nil {
					t.Error(err)
					return
				}
				if n == 0 {
					return
				}
			}
		}()
	}
	wg.Wait()
	if unpublished(t, c.ID) != 0 {
		t.Fatal("rows left unpublished")
	}
	for id, n := range pub.eventIDs() {
		if n != 1 {
			t.Fatalf("event %s published %d times by concurrent relays", id, n)
		}
	}
}

func TestUnknownEventTypeFailsLoudly(t *testing.T) {
	c := testfixture.NewCampaign(t, testPool, 1)
	c.CastMany(t, 1)
	relay := outbox.NewRelay(testPool, &recorder{}, map[string]string{}, 100, nil)
	if _, err := relay.PublishBatch(context.Background()); err == nil {
		t.Fatal("want error for unrouted event type")
	}
	drain(t, outbox.NewRelay(testPool, &recorder{}, topics, 100, nil))
}
