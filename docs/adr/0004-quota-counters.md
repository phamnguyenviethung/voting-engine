# ADR-0004: Quota enforcement with conditional counter upserts

- Status: Accepted
- Date: 2026-11-20

## Context
`SELECT COUNT` followed by `INSERT` is unsafe under concurrency.

## Decision
Counter rows in `voting.vote_quota_usage` keyed by `(scope_key, period_start)`, updated by a
conditional `INSERT ... ON CONFLICT DO UPDATE ... WHERE used + n <= limit RETURNING used`.
Scopes: `FREE_ACTOR_CAMPAIGN_PERIOD` (mandatory), `FREE_ACTOR_CANDIDATE_PERIOD` (optional), and
`PAID_ACTOR_CAMPAIGN_PERIOD` (optional anti-whale cap). Free and paid budgets are separate.
Scopes are updated in a fixed order. Periods use the PostgreSQL clock in the campaign timezone.

A claim whose amount exceeds its limit is rejected before touching the database: the
conditional `WHERE` only guards the `UPDATE` branch, so the first `INSERT` of a counter row
would otherwise bypass the limit (e.g. a limit of 0). Claims run inside a `SAVEPOINT` so a
failing later claim undoes earlier ones.

## Alternatives considered
- Unique constraint per `(actor, campaign, period)`: only works for quota = 1.
- `pg_advisory_xact_lock` per actor followed by counting: correct, but slower and harder to observe.
- Redis `INCR`: not authoritative.

## Consequences
- Row lock contention only between concurrent requests of the same actor.
- Campaign-wide caps would be a hot row; they are out of scope unless sharded counters are added.
