package pow

import (
	"context"
	"time"

	"github.com/redis/go-redis/v9"
)

// RedisGuard is a ReplayGuard on Redis: SET NX with the challenge's remaining lifetime.
type RedisGuard struct {
	client *redis.Client
	prefix string
}

// NewRedisGuard returns a RedisGuard.
func NewRedisGuard(client *redis.Client, prefix string) *RedisGuard {
	return &RedisGuard{client: client, prefix: prefix}
}

// FirstUse records the challenge; false if it was recorded before.
func (g *RedisGuard) FirstUse(ctx context.Context, id string, until time.Time) (bool, error) {
	ttl := max(time.Until(until), time.Second)
	return g.client.SetNX(ctx, g.prefix+"pow:{"+id+"}", 1, ttl).Result()
}
