// Package testkafka provisions throwaway topics on the Kafka broker used by integration tests
// (VOTEE_TEST_KAFKA_BROKERS, default: the docker-compose broker).
package testkafka

import (
	"context"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/twmb/franz-go/pkg/kadm"
	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/votee/voting-service/internal/platform/kafka"
)

// Brokers returns the test broker list.
func Brokers() []string {
	if v := os.Getenv("VOTEE_TEST_KAFKA_BROKERS"); v != "" {
		return strings.Split(v, ",")
	}
	return []string{"localhost:19092"}
}

// Topic creates a uniquely named topic and its DLQ, deleted when the test ends.
func Topic(t testing.TB, partitions int32) string {
	t.Helper()
	client, err := kafka.NewClient(Brokers(), kafka.Security{})
	if err != nil {
		t.Fatal(err)
	}
	name := "test." + strings.ReplaceAll(t.Name(), "/", ".") + "." + uuid.NewString()[:8]
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	if err := kafka.EnsureTopics(ctx, client, partitions, 1, name, name+kafka.DLQSuffix); err != nil {
		client.Close()
		t.Fatalf("create topics (is `make infra-up` running?): %v", err)
	}
	t.Cleanup(func() {
		defer client.Close()
		ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		defer cancel()
		_, _ = kadm.NewClient(client).DeleteTopics(ctx, name, name+kafka.DLQSuffix)
	})
	return name
}

// ReadAll consumes topic from the beginning until n records were read or the timeout expires.
func ReadAll(t testing.TB, topic string, n int, timeout time.Duration) []*kgo.Record {
	t.Helper()
	client, err := kafka.NewClient(Brokers(), kafka.Security{}, kgo.ConsumeTopics(topic),
		kgo.ConsumeResetOffset(kgo.NewOffset().AtStart()))
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	var out []*kgo.Record
	for len(out) < n && ctx.Err() == nil {
		out = append(out, client.PollFetches(ctx).Records()...)
	}
	return out
}

// TotalRecords returns the sum of end offsets of topic (records ever written).
func TotalRecords(t testing.TB, topic string) int64 {
	t.Helper()
	client, err := kafka.NewClient(Brokers(), kafka.Security{})
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	ends, err := kadm.NewClient(client).ListEndOffsets(context.Background(), topic)
	if err != nil {
		t.Fatal(err)
	}
	var total int64
	ends.Each(func(o kadm.ListedOffset) { total += o.Offset })
	return total
}

// WaitCaughtUp waits until group has committed offsets at the end of every partition of topic.
func WaitCaughtUp(t testing.TB, group, topic string, timeout time.Duration) {
	t.Helper()
	client, err := kafka.NewClient(Brokers(), kafka.Security{})
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	admin := kadm.NewClient(client)
	deadline := time.Now().Add(timeout)
	for {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		ends, err1 := admin.ListEndOffsets(ctx, topic)
		committed, err2 := admin.FetchOffsets(ctx, group)
		cancel()
		if err1 == nil && err2 == nil {
			caughtUp := true
			ends.Each(func(o kadm.ListedOffset) {
				c, ok := committed.Lookup(topic, o.Partition)
				if o.Offset > 0 && (!ok || c.At < o.Offset) {
					caughtUp = false
				}
			})
			if caughtUp {
				return
			}
		}
		if time.Now().After(deadline) {
			t.Fatalf("group %s did not catch up on %s", group, topic)
		}
		time.Sleep(200 * time.Millisecond)
	}
}
