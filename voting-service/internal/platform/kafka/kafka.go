// Package kafka wraps franz-go client construction, topic provisioning and publishing.
package kafka

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"

	"github.com/twmb/franz-go/pkg/kadm"
	"github.com/twmb/franz-go/pkg/kerr"
	"github.com/twmb/franz-go/pkg/kgo"
	"github.com/twmb/franz-go/pkg/sasl/scram"
)

// DLQSuffix is appended to a topic name to form its dead-letter topic.
const DLQSuffix = ".dlq"

// Security is how clients reach the brokers. The zero value is a plain connection, as in the development
// containers; Amazon MSK with SCRAM authentication needs TLS and a SASL/SCRAM-SHA-512 login.
type Security struct {
	TLS      bool
	Username string // SASL/SCRAM-SHA-512 user; empty: no SASL
	Password string
}

// Opts returns the client options for the connection settings.
func (s Security) Opts() []kgo.Opt {
	var opts []kgo.Opt
	if s.TLS {
		opts = append(opts, kgo.DialTLSConfig(&tls.Config{MinVersion: tls.VersionTLS12}))
	}
	if s.Username != "" {
		opts = append(opts, kgo.SASL(scram.Auth{User: s.Username, Pass: s.Password}.AsSha512Mechanism()))
	}
	return opts
}

// NewClient creates a client with reliability defaults: idempotent producer (franz-go's
// default) with acks from all in-sync replicas, and the Kafka-compatible murmur2 key
// partitioner so keys map to the same partitions as Java clients (Spring services).
func NewClient(brokers []string, security Security, opts ...kgo.Opt) (*kgo.Client, error) {
	base := []kgo.Opt{
		kgo.SeedBrokers(brokers...),
		kgo.RequiredAcks(kgo.AllISRAcks()),
		kgo.RecordPartitioner(kgo.StickyKeyPartitioner(nil)),
	}
	base = append(base, security.Opts()...)
	client, err := kgo.NewClient(append(base, opts...)...)
	if err != nil {
		return nil, fmt.Errorf("create kafka client: %w", err)
	}
	return client, nil
}

// EnsureTopics creates topics that do not exist yet. Existing topics are left untouched.
func EnsureTopics(ctx context.Context, client *kgo.Client, partitions int32, replicationFactor int16, topics ...string) error {
	admin := kadm.NewClient(client)
	resp, err := admin.CreateTopics(ctx, partitions, replicationFactor, nil, topics...)
	if err != nil {
		return fmt.Errorf("create topics: %w", err)
	}
	for _, t := range resp.Sorted() {
		if t.Err != nil && !errors.Is(t.Err, kerr.TopicAlreadyExists) {
			return fmt.Errorf("create topic %s: %w", t.Topic, t.Err)
		}
	}
	return nil
}

// Publisher produces records synchronously.
type Publisher struct {
	client *kgo.Client
}

// NewPublisher returns a Publisher using client.
func NewPublisher(client *kgo.Client) *Publisher { return &Publisher{client: client} }

// Publish produces all records and waits for every acknowledgement. It returns the first
// error; on error some records may have been written, so callers must tolerate duplicates.
func (p *Publisher) Publish(ctx context.Context, records ...*kgo.Record) error {
	return p.client.ProduceSync(ctx, records...).FirstErr()
}
