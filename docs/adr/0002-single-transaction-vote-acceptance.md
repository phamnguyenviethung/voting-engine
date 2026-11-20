# ADR-0002: Single-transaction vote acceptance in PostgreSQL

- Status: Accepted
- Date: 2026-11-20

## Context
A vote must never be accepted twice, a success response must follow the authoritative commit,
and quota must be correct under concurrency.

## Decision
Accept a vote in one PostgreSQL transaction at `READ COMMITTED` that writes the idempotency
record, vote, vote ledger entry, quota counters, and outbox event. No network calls inside the
transaction. `SET LOCAL transaction_timeout = '5s'`. Respond `201` only after `COMMIT`.

## Alternatives considered
- `SERIALIZABLE`: simpler reasoning, but serialization failures require retries and grow with
  load. Not needed because every invariant is enforced by conditional statements or constraints.
- Redis-first acceptance with asynchronous persistence: fast but not authoritative.

## Consequences
- Correctness depends on statement design (conditional upserts, unique constraints), which must
  be covered by concurrency tests.
- Crash before commit: nothing persisted, retry is safe. Crash after commit: the retry replays
  the stored response.
