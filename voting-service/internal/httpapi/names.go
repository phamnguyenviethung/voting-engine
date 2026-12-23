package httpapi

import (
	"context"
	"errors"
	"sync"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
)

// cachedNames keeps the names of a campaign for ttl so that a ranking read, the hottest public read, does not turn into
// a database read of the snapshot. Names change rarely, and a stale one is harmless. An unknown campaign is cached too,
// briefly, so that probing ids does not reach the database either. While the source fails, the last known entry stays in
// use, so that a database outage does not bring withdrawn candidates back into a ranking served from Redis.
type cachedNames struct {
	src NameDirectory
	ttl time.Duration
	now func() time.Time

	mu      sync.Mutex
	entries map[uuid.UUID]nameEntry
}

type nameEntry struct {
	names   voting.CampaignNames
	missing bool
	expires time.Time
}

// NewCachedNames wraps src with a per-campaign cache of ttl.
func NewCachedNames(src NameDirectory, ttl time.Duration) NameDirectory {
	return &cachedNames{src: src, ttl: ttl, now: time.Now, entries: map[uuid.UUID]nameEntry{}}
}

func (c *cachedNames) CampaignNames(ctx context.Context, campaignID uuid.UUID) (voting.CampaignNames, error) {
	now := c.now()
	c.mu.Lock()
	e, ok := c.entries[campaignID]
	c.mu.Unlock()
	if ok && now.Before(e.expires) {
		if e.missing {
			return voting.CampaignNames{}, voting.ErrCampaignNotFound
		}
		return e.names, nil
	}
	names, err := c.src.CampaignNames(ctx, campaignID)
	switch {
	case err == nil:
		e = nameEntry{names: names, expires: now.Add(c.ttl)}
	case errors.Is(err, voting.ErrCampaignNotFound):
		e = nameEntry{missing: true, expires: now.Add(c.ttl)}
	case ok && !e.missing:
		return e.names, nil
	default:
		return voting.CampaignNames{}, err
	}
	c.mu.Lock()
	if len(c.entries) > 10_000 { // bound the memory: a flood of distinct ids must not grow it without limit
		c.entries = map[uuid.UUID]nameEntry{}
	}
	c.entries[campaignID] = e
	c.mu.Unlock()
	if e.missing {
		return voting.CampaignNames{}, voting.ErrCampaignNotFound
	}
	return names, nil
}
