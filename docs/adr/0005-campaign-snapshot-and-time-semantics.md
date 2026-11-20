# ADR-0005: Campaign snapshot replication and time semantics

- Status: Accepted
- Date: 2026-11-20

## Context
campaign-service owns campaigns, but Voting Core must reject votes for invalid or expired
campaigns without a synchronous call per vote.

## Decision
- campaign-service publishes lifecycle and rule-set events; Voting Core maintains
  `voting.campaign_snapshot` (with `snapshot_version`) and reads it with a plain `SELECT`.
- Acceptance: status in {`SCHEDULED`, `ACTIVE`} and `starts_at <= now() < ends_at`
  (PostgreSQL transaction time). `accepted_at = now()` is stored on the vote.
- While `ACTIVE`, `ends_at` may only be extended. Early termination is an audited END command.
- Finalization starts only after `ends_at + grace`, `grace > transaction_timeout`.
- Until campaign-service exists (Phase 3), snapshots are seeded by an internal endpoint/fixtures.

## Alternatives considered
- Synchronous call to campaign-service per vote: tight coupling and latency on the hot path.
- Voting Core reading the `campaign` schema directly: violates ownership.

## Consequences
- Manual PAUSE and early END are eventually consistent (seconds of lag). Scheduled windows are exact.
