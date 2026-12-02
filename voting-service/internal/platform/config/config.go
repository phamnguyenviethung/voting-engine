// Package config loads process configuration from environment variables.
package config

import (
	"crypto/tls"
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

// Config holds settings shared by voting-service processes.
type Config struct {
	HTTPAddr    string
	DatabaseURL string
	// WorkerDatabaseURL is the connection the workers use (VOTEE_WORKER_DATABASE_URL); empty: DatabaseURL. A separate
	// role lets the database cap the workers' connections and show their load apart from the vote API's, so a heavy
	// scan cannot take the connections a vote needs.
	WorkerDatabaseURL  string
	DBMaxConns         int32
	InternalAPIEnabled bool // development-only snapshot seeding endpoint
	ShutdownTimeout    time.Duration
	KafkaBrokers       []string
	TopicVoteEvents    string
	TopicCampaign      string
	TopicTally         string
	TopicVoteSignals   string // pseudonymous request signals of accepted votes
	// SignalsKey is the secret that hashes client networks into network keys (VOTEE_SIGNALS_KEY). Empty: voting-api
	// records no signals and integrity review has nothing to work on.
	SignalsKey string
	// ClientIPHeader names the header that carries the client address set by the gateway (Envoy:
	// X-Envoy-External-Address). Empty: the TCP peer address. Never a header a client can set unchecked.
	ClientIPHeader string
	// ASNDatabase is the path of an ip2asn TSV file (VOTEE_ASN_DB); empty: no ASN lookups.
	ASNDatabase string
	// PowSecret signs proof-of-work challenges (VOTEE_POW_SECRET); empty disables proofs of work.
	PowSecret string
	// PowDifficulty is the leading zero bits a proof needs (VOTEE_POW_DIFFICULTY, default 18).
	PowDifficulty int
	// PowNetworkVotesPerMinute is how many votes a network sends per minute before it must prove work
	// (VOTEE_POW_NETWORK_VOTES_PER_MIN; 0: only hosting networks must).
	PowNetworkVotesPerMinute int
	InternalHTTPAddr         string
	InternalToken            string // secret other services send in X-Votee-Internal-Token (VOTEE_INTERNAL_TOKEN)
	CreditURL                string
	AuthJWKSURL              string
	AuthIssuer               string
	AuthAudience             string
	// CreditMaxInFlight, CreditBreakerFailures and CreditBreakerOpen protect voting-api from a failing credit-service
	// (VOTEE_CREDIT_MAX_IN_FLIGHT, VOTEE_CREDIT_BREAKER_FAILURES, VOTEE_CREDIT_BREAKER_OPEN).
	CreditMaxInFlight     int
	CreditBreakerFailures int
	CreditBreakerOpen     time.Duration
	AbandonAfter          time.Duration
	RedisAddr             string
	// RedisTLS makes the Redis connection use TLS (VOTEE_REDIS_TLS), as ElastiCache with in-transit encryption requires.
	RedisTLS    bool
	RedisPrefix string
	// KafkaTLS and the SASL pair (VOTEE_KAFKA_TLS, VOTEE_KAFKA_SASL_USERNAME, VOTEE_KAFKA_SASL_PASSWORD) are for brokers
	// that require TLS and SCRAM-SHA-512 login, such as Amazon MSK; both SASL values are set or neither is.
	KafkaTLS           bool
	KafkaSASLUsername  string
	KafkaSASLPassword  string
	RateLimitPerSecond int // per actor; 0 disables
	FinalizationGrace  time.Duration
}

// Load reads configuration from the environment, applying development defaults.
func Load() (Config, error) {
	cfg := Config{
		HTTPAddr:              getenv("VOTEE_HTTP_ADDR", ":8080"),
		DatabaseURL:           getenv("VOTEE_DATABASE_URL", "postgres://voting_service:voting_service@localhost:15432/votee?sslmode=disable"),
		DBMaxConns:            20,
		InternalAPIEnabled:    false,
		ShutdownTimeout:       10 * time.Second,
		KafkaBrokers:          strings.Split(getenv("VOTEE_KAFKA_BROKERS", "localhost:19092"), ","),
		TopicVoteEvents:       getenv("VOTEE_TOPIC_VOTE_EVENTS", "votee.voting.vote-events.v1"),
		TopicCampaign:         getenv("VOTEE_TOPIC_CAMPAIGN_EVENTS", "votee.campaign.campaign-events.v1"),
		TopicTally:            getenv("VOTEE_TOPIC_TALLY_EVENTS", "votee.voting.tally-events.v1"),
		TopicVoteSignals:      getenv("VOTEE_TOPIC_VOTE_SIGNALS", "votee.voting.vote-signals.v1"),
		SignalsKey:            os.Getenv("VOTEE_SIGNALS_KEY"),
		ClientIPHeader:        os.Getenv("VOTEE_CLIENT_IP_HEADER"),
		ASNDatabase:           os.Getenv("VOTEE_ASN_DB"),
		PowSecret:             os.Getenv("VOTEE_POW_SECRET"),
		PowDifficulty:         18,
		InternalHTTPAddr:      getenv("VOTEE_INTERNAL_HTTP_ADDR", "127.0.0.1:8090"),
		InternalToken:         os.Getenv("VOTEE_INTERNAL_TOKEN"),
		CreditURL:             getenv("VOTEE_CREDIT_URL", "http://localhost:8082"),
		AuthJWKSURL:           getenv("VOTEE_AUTH_JWKS_URL", "http://localhost:8083/.well-known/jwks.json"),
		AuthIssuer:            getenv("VOTEE_AUTH_ISSUER", "votee-identity"),
		AuthAudience:          getenv("VOTEE_AUTH_AUDIENCE", "votee"),
		CreditMaxInFlight:     128,
		CreditBreakerFailures: 5,
		CreditBreakerOpen:     10 * time.Second,
		AbandonAfter:          2 * time.Minute,
		RedisAddr:             getenv("VOTEE_REDIS_ADDR", "localhost:16379"),
		RedisPrefix:           getenv("VOTEE_REDIS_PREFIX", "votee:"),
		RateLimitPerSecond:    20,
		FinalizationGrace:     10 * time.Second,
	}
	for _, v := range []struct {
		key string
		dst *int
	}{{"VOTEE_POW_DIFFICULTY", &cfg.PowDifficulty}, {"VOTEE_POW_NETWORK_VOTES_PER_MIN", &cfg.PowNetworkVotesPerMinute},
		{"VOTEE_CREDIT_MAX_IN_FLIGHT", &cfg.CreditMaxInFlight}, {"VOTEE_CREDIT_BREAKER_FAILURES", &cfg.CreditBreakerFailures}} {
		if raw := os.Getenv(v.key); raw != "" {
			n, err := strconv.Atoi(raw)
			if err != nil || n < 0 || (v.key == "VOTEE_POW_DIFFICULTY" && n > 30) || (strings.HasPrefix(v.key, "VOTEE_CREDIT_") && n < 1) {
				return cfg, fmt.Errorf("%s: invalid value %q", v.key, raw)
			}
			*v.dst = n
		}
	}
	cfg.WorkerDatabaseURL = getenv("VOTEE_WORKER_DATABASE_URL", cfg.DatabaseURL)
	for _, v := range []struct {
		key string
		dst *bool
	}{{"VOTEE_REDIS_TLS", &cfg.RedisTLS}, {"VOTEE_KAFKA_TLS", &cfg.KafkaTLS}} {
		if raw := os.Getenv(v.key); raw != "" {
			b, err := strconv.ParseBool(raw)
			if err != nil {
				return Config{}, fmt.Errorf("parse %s: %w", v.key, err)
			}
			*v.dst = b
		}
	}
	cfg.KafkaSASLUsername = os.Getenv("VOTEE_KAFKA_SASL_USERNAME")
	cfg.KafkaSASLPassword = os.Getenv("VOTEE_KAFKA_SASL_PASSWORD")
	if (cfg.KafkaSASLUsername == "") != (cfg.KafkaSASLPassword == "") {
		return Config{}, fmt.Errorf("VOTEE_KAFKA_SASL_USERNAME and VOTEE_KAFKA_SASL_PASSWORD must be set together")
	}
	if cfg.KafkaSASLUsername != "" && !cfg.KafkaTLS {
		return Config{}, fmt.Errorf("VOTEE_KAFKA_SASL_USERNAME needs VOTEE_KAFKA_TLS: the password must not cross the network in clear text")
	}
	if raw := os.Getenv("VOTEE_RATE_LIMIT_PER_SEC"); raw != "" {
		n, err := strconv.Atoi(raw)
		if err != nil || n < 0 {
			return Config{}, fmt.Errorf("VOTEE_RATE_LIMIT_PER_SEC must be a non-negative integer")
		}
		cfg.RateLimitPerSecond = n
	}
	if raw := os.Getenv("VOTEE_FINALIZATION_GRACE"); raw != "" {
		d, err := time.ParseDuration(raw)
		if err != nil || d <= 5*time.Second {
			return Config{}, fmt.Errorf("VOTEE_FINALIZATION_GRACE must exceed the 5s transaction timeout")
		}
		cfg.FinalizationGrace = d
	}
	if raw := os.Getenv("VOTEE_DB_MAX_CONNS"); raw != "" {
		n, err := strconv.ParseInt(raw, 10, 32)
		if err != nil || n < 1 {
			return Config{}, fmt.Errorf("VOTEE_DB_MAX_CONNS must be a positive integer")
		}
		cfg.DBMaxConns = int32(n)
	}
	if raw := os.Getenv("VOTEE_INTERNAL_API_ENABLED"); raw != "" {
		b, err := strconv.ParseBool(raw)
		if err != nil {
			return Config{}, fmt.Errorf("parse VOTEE_INTERNAL_API_ENABLED: %w", err)
		}
		cfg.InternalAPIEnabled = b
	}
	if raw := os.Getenv("VOTEE_ATTEMPT_ABANDON_AFTER"); raw != "" {
		d, err := time.ParseDuration(raw)
		if err != nil || d < 30*time.Second {
			return Config{}, fmt.Errorf("VOTEE_ATTEMPT_ABANDON_AFTER must be a duration >= 30s")
		}
		cfg.AbandonAfter = d
	}
	if raw := os.Getenv("VOTEE_CREDIT_BREAKER_OPEN"); raw != "" {
		d, err := time.ParseDuration(raw)
		if err != nil || d < time.Second {
			return Config{}, fmt.Errorf("VOTEE_CREDIT_BREAKER_OPEN must be a duration >= 1s")
		}
		cfg.CreditBreakerOpen = d
	}
	if raw := os.Getenv("VOTEE_SHUTDOWN_TIMEOUT"); raw != "" {
		d, err := time.ParseDuration(raw)
		if err != nil {
			return Config{}, fmt.Errorf("parse VOTEE_SHUTDOWN_TIMEOUT: %w", err)
		}
		cfg.ShutdownTimeout = d
	}
	return cfg, nil
}

// RedisTLSConfig is the TLS configuration of the Redis client, nil for a plain connection.
func (c Config) RedisTLSConfig() *tls.Config {
	if !c.RedisTLS {
		return nil
	}
	return &tls.Config{MinVersion: tls.VersionTLS12}
}

func getenv(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}
