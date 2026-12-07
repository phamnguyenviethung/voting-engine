package e2e

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/outbox"
	"github.com/votee/voting-service/internal/platform/kafka"
	"github.com/votee/voting-service/internal/platform/testfixture"
	"github.com/votee/voting-service/internal/platform/testkafka"
	"github.com/votee/voting-service/internal/ranking"
)

// crashOnce produces the first batch to Kafka and then reports a failure, simulating a relay
// that dies after the broker acknowledged but before rows were marked as published.
type crashOnce struct {
	inner   outbox.Publisher
	mu      sync.Mutex
	crashed bool
}

func (c *crashOnce) Publish(ctx context.Context, records ...*kgo.Record) error {
	if err := c.inner.Publish(ctx, records...); err != nil {
		return err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.crashed {
		c.crashed = true
		return errors.New("simulated crash after produce")
	}
	return nil
}

func startProjector(t *testing.T, ctx context.Context, topic, group string) {
	t.Helper()
	client, err := kafka.NewClient(testkafka.Brokers(), kafka.Security{}, kafka.ConsumerGroupOpts(group, topic)...)
	if err != nil {
		t.Fatal(err)
	}
	consumer := ranking.NewConsumer(client, ranking.NewProjector(pool), kafka.NewPublisher(client), nil)
	done := make(chan struct{})
	go func() {
		defer close(done)
		_ = consumer.Run(ctx)
	}()
	t.Cleanup(func() { <-done; client.Close() })
}

// waitConsistent waits until every ledger entry of the campaign has been applied, then
// requires zero drift.
func waitConsistent(t *testing.T, p *ranking.Projector, campaignID uuid.UUID) {
	t.Helper()
	deadline := time.Now().Add(45 * time.Second)
	for {
		r, err := p.Reconcile(context.Background(), campaignID)
		if err != nil {
			t.Fatal(err)
		}
		if len(r.Drifts) > 0 {
			t.Fatalf("projection drift: %+v", r.Drifts)
		}
		if r.UnappliedEntries == 0 {
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("projection still lagging: %d unapplied entries", r.UnappliedEntries)
		}
		time.Sleep(200 * time.Millisecond)
	}
}

func TestPipelineSurvivesDuplicatesPoisonAndReplay(t *testing.T) {
	topic := testkafka.Topic(t, 3)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	c := testfixture.NewCampaign(t, pool, 4)
	var wg sync.WaitGroup
	for w := range 8 { // concurrent voters
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := range 25 {
				c.Cast(t, fmt.Sprintf("voter-%d", w), (w+i)%4, 1+i%2)
			}
		}()
	}
	wg.Wait()

	producer, err := kafka.NewClient(testkafka.Brokers(), kafka.Security{})
	if err != nil {
		t.Fatal(err)
	}
	defer producer.Close()
	publisher := kafka.NewPublisher(producer)
	// Other tests of this package share the database and its outbox (invalidations, final tallies, signals), so every
	// event type Voting Core writes is routed; the assertions below only look at this test's campaign.
	side := testkafka.Topic(t, 1)
	routes := map[string]string{events.TypeVoteAccepted: topic, events.TypeVoteInvalidated: topic,
		events.TypeVoteSignalsRecorded: side, events.TypeFinalTallyComputed: side, events.TypeCreditReleaseRequested: side,
		events.TypeReviewCleared: side}

	// 1. Relay crashes once after producing → the first batch is published twice.
	relay := outbox.NewRelay(pool, &crashOnce{inner: publisher}, routes, 50, nil)
	if _, err := relay.PublishBatch(ctx); err == nil {
		t.Fatal("expected simulated crash")
	}
	for {
		n, err := relay.PublishBatch(ctx)
		if err != nil {
			t.Fatal(err)
		}
		if n == 0 {
			break
		}
	}

	// 2. A poison record lands in the middle of the topic.
	poison := &kgo.Record{Topic: topic, Key: []byte(c.Candidates[0].String()), Value: []byte("not-json")}
	if err := publisher.Publish(ctx, poison); err != nil {
		t.Fatal(err)
	}

	// 200 events + at least one re-published batch of 50 + the poison record.
	if total := testkafka.TotalRecords(t, topic); total < 200+50+1 {
		t.Fatalf("topic holds %d records; the crash should have produced duplicates", total)
	}

	p := ranking.NewProjector(pool)
	group := "projector-" + uuid.NewString()
	startProjector(t, ctx, topic, group)
	testkafka.WaitCaughtUp(t, group, topic, 45*time.Second)
	waitConsistent(t, p, c.ID)
	first, err := p.LiveRanking(ctx, c.ID, 10)
	if err != nil {
		t.Fatal(err)
	}

	dlq := testkafka.ReadAll(t, topic+kafka.DLQSuffix, 1, 20*time.Second)
	if len(dlq) != 1 || string(dlq[0].Value) != "not-json" {
		t.Fatalf("DLQ records = %d, want the poison record", len(dlq))
	}

	// 3. Replay the whole topic with a fresh consumer group: nothing changes.
	replayGroup := "replay-" + uuid.NewString()
	startProjector(t, ctx, topic, replayGroup)
	testkafka.WaitCaughtUp(t, replayGroup, topic, 45*time.Second)
	waitConsistent(t, p, c.ID)
	replayed, _ := p.LiveRanking(ctx, c.ID, 10)
	if fmt.Sprint(first) != fmt.Sprint(replayed) {
		t.Fatalf("replay changed ranking:\n%v\n%v", first, replayed)
	}

	// 4. Drop the projection and rebuild it from the ledger: same result.
	if _, err := p.RebuildCampaign(ctx, c.ID); err != nil {
		t.Fatal(err)
	}
	rebuilt, _ := p.LiveRanking(ctx, c.ID, 10)
	if len(rebuilt) != len(first) {
		t.Fatalf("rebuild: %v vs %v", rebuilt, first)
	}
	for i := range first {
		if rebuilt[i].CandidateID != first[i].CandidateID || rebuilt[i].Points != first[i].Points {
			t.Fatalf("rebuild differs at %d: %+v vs %+v", i, rebuilt[i], first[i])
		}
	}
	cancel()
}
