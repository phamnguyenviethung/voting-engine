// Package testredis gives each test an isolated key prefix on the test Redis
// (VOTEE_TEST_REDIS_ADDR, default: the docker-compose instance).
package testredis

import (
	"context"
	"os"
	"testing"

	"github.com/google/uuid"
	"github.com/redis/go-redis/v9"
)

// Client returns a client and a unique key prefix; keys under the prefix are deleted at cleanup.
func Client(t testing.TB) (*redis.Client, string) {
	t.Helper()
	addr := os.Getenv("VOTEE_TEST_REDIS_ADDR")
	if addr == "" {
		addr = "localhost:16379"
	}
	c := redis.NewClient(&redis.Options{Addr: addr})
	if err := c.Ping(context.Background()).Err(); err != nil {
		t.Fatalf("redis (is `make infra-up` running?): %v", err)
	}
	prefix := "test:" + uuid.NewString()[:8] + ":"
	t.Cleanup(func() {
		ctx := context.Background()
		iter := c.Scan(ctx, 0, prefix+"*", 100).Iterator()
		for iter.Next(ctx) {
			c.Del(ctx, iter.Val())
		}
		_ = c.Close()
	})
	return c, prefix
}
