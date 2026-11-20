package ranking_test

import (
	"time"

	"github.com/redis/go-redis/v9"
)

// newDeadRedis points at a port where nothing listens.
func newDeadRedis() *redis.Client {
	return redis.NewClient(&redis.Options{Addr: "127.0.0.1:1", DialTimeout: 100 * time.Millisecond, MaxRetries: -1})
}
