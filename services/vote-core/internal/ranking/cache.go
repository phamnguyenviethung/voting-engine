package ranking

import (
	"context"
	"fmt"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/google/uuid"
	"github.com/redis/go-redis/v9"
)

// Cache holds live rankings for fast reads. It is never authoritative.
type Cache interface {
	// Put stores absolute tallies; writes older than the cached version are ignored.
	Put(ctx context.Context, tallies []Tally) error
	// Top returns the best candidates; found is false when the campaign is not cached.
	Top(ctx context.Context, campaignID uuid.UUID, limit int) (standings []Standing, found bool, err error)
}

// RedisCache stores each campaign as a sorted set (score = points) plus a hash with the tally
// version (entries applied), vote count and update time of every member.
type RedisCache struct {
	client *redis.Client
	prefix string
	ttl    time.Duration
}

// NewRedisCache returns a cache using client. prefix namespaces keys (tests use unique prefixes).
func NewRedisCache(client *redis.Client, prefix string) *RedisCache {
	return &RedisCache{client: client, prefix: prefix, ttl: 30 * 24 * time.Hour}
}

func (c *RedisCache) keys(campaignID uuid.UUID) (scores, meta string) {
	base := c.prefix + "ranking:{" + campaignID.String() + "}"
	return base + ":points", base + ":meta"
}

// putScript writes a member only if its version is >= the cached one, so concurrent projectors
// and rebuilds can write in any order without moving the cache backwards. Both keys share a
// hash tag, so the script also works on Redis Cluster.
var putScript = redis.NewScript(`
for i = 1, #ARGV - 1, 4 do
  local member, points, version, meta = ARGV[i], ARGV[i+1], tonumber(ARGV[i+2]), ARGV[i+3]
  local current = redis.call('HGET', KEYS[2], member)
  local currentVersion = -1
  if current then currentVersion = tonumber(string.match(current, '^(%d+)|')) end
  if version >= currentVersion then
    redis.call('ZADD', KEYS[1], points, member)
    redis.call('HSET', KEYS[2], member, meta)
  end
end
local ttl = tonumber(ARGV[#ARGV])
redis.call('PEXPIRE', KEYS[1], ttl)
redis.call('PEXPIRE', KEYS[2], ttl)
return 1
`)

// Put implements Cache.
func (c *RedisCache) Put(ctx context.Context, tallies []Tally) error {
	byCampaign := map[uuid.UUID][]Tally{}
	for _, t := range tallies {
		byCampaign[t.CampaignID] = append(byCampaign[t.CampaignID], t)
	}
	for campaign, ts := range byCampaign {
		scores, meta := c.keys(campaign)
		args := make([]any, 0, len(ts)*4+1)
		for _, t := range ts {
			args = append(args, t.CandidateID.String(), t.Points, t.Entries,
				fmt.Sprintf("%d|%d|%d", t.Entries, t.Votes, t.UpdatedAt.UnixMilli()))
		}
		args = append(args, c.ttl.Milliseconds())
		if err := putScript.Run(ctx, c.client, []string{scores, meta}, args...).Err(); err != nil {
			return fmt.Errorf("redis put campaign %s: %w", campaign, err)
		}
	}
	return nil
}

// Top implements Cache.
func (c *RedisCache) Top(ctx context.Context, campaignID uuid.UUID, limit int) ([]Standing, bool, error) {
	scores, meta := c.keys(campaignID)
	zs, err := c.client.ZRevRangeWithScores(ctx, scores, 0, int64(limit-1)).Result()
	if err != nil {
		return nil, false, fmt.Errorf("redis top: %w", err)
	}
	if len(zs) == 0 {
		return nil, false, nil
	}
	members := make([]string, len(zs))
	for i, z := range zs {
		members[i] = z.Member.(string)
	}
	metas, err := c.client.HMGet(ctx, meta, members...).Result()
	if err != nil {
		return nil, false, fmt.Errorf("redis meta: %w", err)
	}
	out := make([]Standing, 0, len(zs))
	for i, z := range zs {
		id, err := uuid.Parse(members[i])
		if err != nil {
			continue
		}
		s := Standing{CandidateID: id, Points: int64(z.Score)}
		if m, ok := metas[i].(string); ok {
			parts := strings.Split(m, "|")
			if len(parts) == 3 {
				s.VoteCount, _ = strconv.ParseInt(parts[1], 10, 64)
				ms, _ := strconv.ParseInt(parts[2], 10, 64)
				s.UpdatedAt = time.UnixMilli(ms).UTC()
			}
		}
		out = append(out, s)
	}
	// Same order and "1224" ranks as the PostgreSQL query.
	slices.SortStableFunc(out, func(a, b Standing) int {
		if a.Points != b.Points {
			if a.Points > b.Points {
				return -1
			}
			return 1
		}
		return strings.Compare(a.CandidateID.String(), b.CandidateID.String())
	})
	for i := range out {
		if i > 0 && out[i].Points == out[i-1].Points {
			out[i].Rank = out[i-1].Rank
		} else {
			out[i].Rank = int64(i + 1)
		}
	}
	return out, true, nil
}

// Reader serves live rankings from the cache, falling back to PostgreSQL (and re-warming the
// cache) when the cache is cold or unavailable.
type Reader struct {
	projector *Projector
	cache     Cache
}

// NewReader returns a Reader; cache may be nil.
func NewReader(projector *Projector, cache Cache) *Reader {
	return &Reader{projector: projector, cache: cache}
}

// LiveView is a live ranking with the store it was served from.
type LiveView struct {
	Standings []Standing
	Source    string // "redis" or "postgres"
}

// Live returns the live ranking of a campaign.
func (r *Reader) Live(ctx context.Context, campaignID uuid.UUID, limit int) (LiveView, error) {
	if r.cache != nil {
		if s, found, err := r.cache.Top(ctx, campaignID, limit); err == nil && found {
			return LiveView{Standings: s, Source: "redis"}, nil
		}
	}
	s, err := r.projector.LiveRanking(ctx, campaignID, limit)
	if err != nil {
		return LiveView{}, err
	}
	if r.cache != nil && len(s) > 0 {
		_, _ = r.projector.WarmCache(ctx, campaignID) // best effort
	}
	return LiveView{Standings: s, Source: "postgres"}, nil
}
