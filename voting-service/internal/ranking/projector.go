// Package ranking maintains the live ranking projection: a derived, eventually
// consistent tally per candidate that can always be rebuilt from voting.vote_ledger_entry.
package ranking

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"log/slog"
	"slices"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/platform/metrics"
)

// ErrPoison marks an event that can never be processed (malformed or unsupported). Such
// events go to the dead-letter topic instead of blocking the partition.
var ErrPoison = errors.New("poison event")

// Entry is one ledger entry as seen by the projection.
type Entry struct {
	LedgerEntryID int64
	CampaignID    uuid.UUID
	CandidateID   uuid.UUID
	Points        int64
	Votes         int64
}

// Decode turns a Kafka record value into an Entry. ok is false for event types the
// projection does not care about.
func Decode(value []byte) (entry Entry, ok bool, err error) {
	var env events.Envelope
	if err := json.Unmarshal(value, &env); err != nil {
		return Entry{}, false, fmt.Errorf("%w: envelope: %v", ErrPoison, err)
	}
	switch env.EventType {
	case events.TypeVoteAccepted:
		if env.SchemaVersion != 1 {
			return Entry{}, false, fmt.Errorf("%w: %s schema version %d not supported", ErrPoison, env.EventType, env.SchemaVersion)
		}
		var p events.VoteAcceptedV1
		if err := json.Unmarshal(env.Payload, &p); err != nil {
			return Entry{}, false, fmt.Errorf("%w: payload: %v", ErrPoison, err)
		}
		if p.LedgerEntryID <= 0 || p.CampaignID == uuid.Nil || p.CandidateID == uuid.Nil || p.Points <= 0 || p.VoteCount <= 0 {
			return Entry{}, false, fmt.Errorf("%w: incomplete VoteAccepted %s", ErrPoison, env.EventID)
		}
		return Entry{LedgerEntryID: p.LedgerEntryID, CampaignID: p.CampaignID, CandidateID: p.CandidateID,
			Points: int64(p.Points), Votes: int64(p.VoteCount)}, true, nil
	case events.TypeVoteInvalidated:
		if env.SchemaVersion != 1 {
			return Entry{}, false, fmt.Errorf("%w: %s schema version %d not supported", ErrPoison, env.EventType, env.SchemaVersion)
		}
		var p events.VoteInvalidatedV1
		if err := json.Unmarshal(env.Payload, &p); err != nil {
			return Entry{}, false, fmt.Errorf("%w: payload: %v", ErrPoison, err)
		}
		if p.LedgerEntryID <= 0 || p.CampaignID == uuid.Nil || p.CandidateID == uuid.Nil || p.PointsDelta >= 0 || p.VoteCount <= 0 {
			return Entry{}, false, fmt.Errorf("%w: incomplete VoteInvalidated %s", ErrPoison, env.EventID)
		}
		return Entry{LedgerEntryID: p.LedgerEntryID, CampaignID: p.CampaignID, CandidateID: p.CandidateID,
			Points: int64(p.PointsDelta), Votes: -int64(p.VoteCount)}, true, nil
	default:
		return Entry{}, false, nil
	}
}

// Projector applies entries to the projection tables and, optionally, mirrors the resulting
// absolute tallies into a cache (Redis) after each commit.
type Projector struct {
	pool  *pgxpool.Pool
	cache Cache
	log   *slog.Logger
}

// ProjectorOption configures a Projector.
type ProjectorOption func(*Projector)

// WithCache mirrors committed tallies into c. Cache failures never fail an apply: the cache is
// an optimization and is repaired by later writes or by ranking-cache-warm.
func WithCache(c Cache, log *slog.Logger) ProjectorOption {
	return func(p *Projector) { p.cache, p.log = c, log }
}

// NewProjector returns a Projector backed by pool.
func NewProjector(pool *pgxpool.Pool, opts ...ProjectorOption) *Projector {
	p := &Projector{pool: pool, log: slog.New(slog.DiscardHandler)}
	for _, o := range opts {
		o(p)
	}
	return p
}

// Tally is the absolute projected state of one candidate. Entries (ledger entries applied) only
// grows, so it orders tally versions for the cache.
type Tally struct {
	CampaignID  uuid.UUID
	CandidateID uuid.UUID
	Points      int64
	Votes       int64
	Entries     int64
	UpdatedAt   time.Time
}

// mirror copies the tallies of a batch, committed before, into the cache. A campaign that is not cached (never was,
// expired, or Redis lost it) is loaded whole: the batch holds only some of its candidates. Both writes are versioned per
// candidate, so concurrent projectors converge in any order.
func (p *Projector) mirror(ctx context.Context, tallies []Tally) {
	if p.cache == nil || len(tallies) == 0 {
		return
	}
	missing, err := p.cache.Update(ctx, tallies)
	if err != nil {
		p.log.Warn("ranking cache update failed", "error", err, "tallies", len(tallies))
	}
	for _, campaign := range missing {
		if _, err := p.WarmCache(ctx, campaign); err != nil {
			p.log.Warn("ranking cache load failed", "error", err, "campaign", campaign)
		}
	}
}

// advisoryNamespace separates ranking locks from other advisory lock users.
const advisoryNamespace int32 = 0x52414e4b // "RANK"

// campaignLockKey maps a campaign to an advisory lock key. Collisions only serialize two
// campaigns' rebuilds, they never affect correctness.
func campaignLockKey(id uuid.UUID) int32 {
	h := fnv.New32a()
	h.Write(id[:])
	return int32(binary.BigEndian.Uint32(h.Sum(nil)))
}

type tallyKey struct{ campaign, candidate uuid.UUID }

type tallyDelta struct{ points, votes, entries int64 }

// Apply idempotently applies entries in one transaction and returns how many were new.
//
// Concurrency: projectors take a SHARED advisory lock per campaign (they never block each
// other) while a rebuild takes it EXCLUSIVELY, so a rebuild never interleaves with an apply.
// Deltas are aggregated per candidate so each batch updates a tally row at most once.
func (p *Projector) Apply(ctx context.Context, entries []Entry) (int, error) {
	if len(entries) == 0 {
		return 0, nil
	}
	byID := make(map[int64]Entry, len(entries)) // duplicates inside one batch
	for _, e := range entries {
		byID[e.LedgerEntryID] = e
	}
	// Insert in ascending entry order. Two projectors inserting overlapping entries wait on
	// each other's uncommitted unique keys; inconsistent orders would deadlock (this happens
	// for real during consumer-group rebalances).
	ids := make([]int64, 0, len(byID))
	for id := range byID {
		ids = append(ids, id)
	}
	slices.Sort(ids)
	campaignOf := make([]uuid.UUID, 0, len(ids))
	campaigns := map[uuid.UUID]bool{}
	for _, id := range ids {
		e := byID[id]
		campaignOf = append(campaignOf, e.CampaignID)
		campaigns[e.CampaignID] = true
	}

	applied := 0
	var updated []Tally
	err := pgx.BeginTxFunc(ctx, p.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		if err := lockCampaigns(ctx, tx, campaigns, true); err != nil {
			return err
		}

		rows, err := tx.Query(ctx, `
			INSERT INTO ranking.applied_ledger_entry (entry_id, campaign_id)
			SELECT id, c FROM unnest($1::bigint[], $2::uuid[]) WITH ORDINALITY AS u(id, c, ord)
			 ORDER BY ord
			ON CONFLICT (entry_id) DO NOTHING
			RETURNING entry_id`, ids, campaignOf)
		if err != nil {
			return fmt.Errorf("mark entries applied: %w", err)
		}
		fresh, err := pgx.CollectRows(rows, pgx.RowTo[int64])
		if err != nil {
			return fmt.Errorf("collect applied entries: %w", err)
		}
		applied = len(fresh)
		if applied == 0 {
			return nil
		}

		deltas := map[tallyKey]*tallyDelta{}
		for _, id := range fresh {
			e := byID[id]
			k := tallyKey{e.CampaignID, e.CandidateID}
			d := deltas[k]
			if d == nil {
				d = &tallyDelta{}
				deltas[k] = d
			}
			d.points += e.Points
			d.votes += e.Votes
			d.entries++
		}
		keys := make([]tallyKey, 0, len(deltas))
		for k := range deltas {
			keys = append(keys, k)
		}
		// Deterministic row-lock order across concurrent projectors.
		slices.SortFunc(keys, func(a, b tallyKey) int {
			if c := compareUUID(a.campaign, b.campaign); c != 0 {
				return c
			}
			return compareUUID(a.candidate, b.candidate)
		})
		var cs, ds []uuid.UUID
		var ps, vs, ns []int64
		for _, k := range keys {
			d := deltas[k]
			cs, ds = append(cs, k.campaign), append(ds, k.candidate)
			ps, vs, ns = append(ps, d.points), append(vs, d.votes), append(ns, d.entries)
		}
		rows, err = tx.Query(ctx, `
			INSERT INTO ranking.candidate_tally AS t
			    (campaign_id, candidate_id, points, vote_count, entries_applied, updated_at)
			SELECT c, d, p, v, n, now()
			  FROM unnest($1::uuid[], $2::uuid[], $3::bigint[], $4::bigint[], $5::bigint[]) AS u(c, d, p, v, n)
			ON CONFLICT (campaign_id, candidate_id) DO UPDATE
			   SET points = t.points + EXCLUDED.points,
			       vote_count = t.vote_count + EXCLUDED.vote_count,
			       entries_applied = t.entries_applied + EXCLUDED.entries_applied,
			       updated_at = EXCLUDED.updated_at
			RETURNING campaign_id, candidate_id, points, vote_count, entries_applied, updated_at`, cs, ds, ps, vs, ns)
		if err != nil {
			return fmt.Errorf("update tallies: %w", err)
		}
		updated, err = pgx.CollectRows(rows, scanTally)
		if err != nil {
			return fmt.Errorf("update tallies: %w", err)
		}
		return nil
	})
	if err != nil {
		return 0, err
	}
	p.mirror(ctx, updated)
	metrics.RankingEntries.WithLabelValues("applied").Add(float64(applied))
	metrics.RankingEntries.WithLabelValues("duplicate").Add(float64(len(entries) - applied))
	return applied, nil
}

func scanTally(r pgx.CollectableRow) (Tally, error) {
	var t Tally
	err := r.Scan(&t.CampaignID, &t.CandidateID, &t.Points, &t.Votes, &t.Entries, &t.UpdatedAt)
	t.UpdatedAt = t.UpdatedAt.UTC()
	return t, err
}

// CampaignTallies returns the projected tallies of a campaign.
func (p *Projector) CampaignTallies(ctx context.Context, campaignID uuid.UUID) ([]Tally, error) {
	rows, err := p.pool.Query(ctx, `
		SELECT campaign_id, candidate_id, points, vote_count, entries_applied, updated_at
		  FROM ranking.candidate_tally WHERE campaign_id = $1`, campaignID)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, scanTally)
}

// WarmCache copies a campaign's projection into the cache.
func (p *Projector) WarmCache(ctx context.Context, campaignID uuid.UUID) (int, error) {
	if p.cache == nil {
		return 0, nil
	}
	t, err := p.CampaignTallies(ctx, campaignID)
	if err != nil {
		return 0, err
	}
	return len(t), p.cache.Put(ctx, t)
}

func lockCampaigns(ctx context.Context, tx pgx.Tx, campaigns map[uuid.UUID]bool, shared bool) error {
	keys := make([]int32, 0, len(campaigns))
	for c := range campaigns {
		keys = append(keys, campaignLockKey(c))
	}
	slices.Sort(keys)
	keys = slices.Compact(keys)
	fn := "pg_advisory_xact_lock"
	if shared {
		fn = "pg_advisory_xact_lock_shared"
	}
	for _, k := range keys {
		if _, err := tx.Exec(ctx, `SELECT `+fn+`($1, $2)`, advisoryNamespace, k); err != nil {
			return fmt.Errorf("lock campaign: %w", err)
		}
	}
	return nil
}

func compareUUID(a, b uuid.UUID) int {
	for i := range a {
		if a[i] != b[i] {
			if a[i] < b[i] {
				return -1
			}
			return 1
		}
	}
	return 0
}
