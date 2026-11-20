// Package ratelimit implements a fixed-window rate limiter on Redis. It protects the vote API
// from abuse; it is not part of vote correctness, so callers fail open when Redis is down.
package ratelimit

import (
	"context"
	"fmt"
	"time"

	"github.com/redis/go-redis/v9"
)

// Limiter allows at most Limit requests per key per Window.
type Limiter struct {
	client *redis.Client
	prefix string
	limit  int64
	window time.Duration
}

// New returns a Limiter.
func New(client *redis.Client, prefix string, limit int, window time.Duration) *Limiter {
	return &Limiter{client: client, prefix: prefix, limit: int64(limit), window: window}
}

// INCR and PEXPIRE run atomically so a key can never be left without expiry.
var incrScript = redis.NewScript(`
local n = redis.call('INCR', KEYS[1])
if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
return {n, redis.call('PTTL', KEYS[1])}
`)

// Allow records a request for key. It returns whether the request is allowed and, if not, when
// the window resets.
func (l *Limiter) Allow(ctx context.Context, key string) (bool, time.Duration, error) {
	windowStart := time.Now().UnixMilli() / l.window.Milliseconds()
	k := fmt.Sprintf("%srl:{%s}:%d", l.prefix, key, windowStart)
	res, err := incrScript.Run(ctx, l.client, []string{k}, l.window.Milliseconds()).Int64Slice()
	if err != nil {
		return true, 0, fmt.Errorf("rate limit: %w", err)
	}
	if res[0] > l.limit {
		return false, time.Duration(max(res[1], 1)) * time.Millisecond, nil
	}
	return true, 0, nil
}
