# ADR-0008: Ranking as a recoverable projection

- Status: Accepted
- Date: 2026-11-20

## Context
Ranking is derived from accepted votes. Live ranking may lag; final ranking must be auditable.

## Decision
- Live: projector updates `ranking.candidate_tally` + `ranking.applied_ledger_entry` per batch
  (aggregated per candidate); Phase 4 adds a Redis ZSET with absolute scores guarded by version.
- Deduplicate on `ledger_entry_id` rather than `event_id` (revised in Phase 2): the fact's own
  identity survives re-publication and lets a rebuild record exactly which entries it counted.
- Projectors hold a shared advisory lock per campaign; rebuilds hold it exclusively and compute
  marks and tallies in one statement.
- Final: computed from `voting.vote_ledger_entry` into versioned `final_tally` rows with a
  ledger watermark and checksum. Corrections append negative ledger entries and create a new
  tally version.
- Recovery: rebuild the projection from the ledger or by replaying Kafka.

## Alternatives considered
- Synchronous per-candidate counter in the vote transaction: hot rows under load.
- Redis-only with `SADD` dedup + `ZINCRBY`: fewer parts but an unbounded dedup set and no
  authoritative rebuild.

- Dedup by `event_id` (`processed_event`): generic, but a rebuild from the ledger cannot know
  which event ids it covered, so a later replay would double count.

## Consequences
- Live ranking is eventually consistent; final ranking never depends on the projection.
