# ADR-0009: Finalization protocol and corrections

- Status: Accepted
- Date: 2026-11-20

## Context
"Ended" (no more votes) is not "finalized" (auditable result). The final result must include
every accepted vote and must remain correctable without rewriting history. campaign-service
decides when voting ends; Voting Core decides which votes were accepted.

## Decision
- campaign-service moves ENDED → FINALIZING once `now ≥ ends_at + grace` (grace > the vote
  transaction timeout) and publishes `FinalizationRequested{snapshot_version}`.
- The Go finalizer computes a tally only when Voting Core's own snapshot is at least that
  version and closed, and the barrier has passed on the database clock; otherwise it retries.
- Tallies are append-only versions (`final_tally_run`, `final_tally`) with a ledger watermark and
  checksum, computed from the ledger in one statement. Recomputing with an unchanged ledger
  returns the existing version.
- Corrections append a negative ledger entry; for a finalized campaign a new tally version is
  computed in the same transaction and published. campaign-service records it as a correction.

## Alternatives considered
- Finalize on the time barrier alone: misses votes accepted while a manual END was still in
  flight to Voting Core.
- Synchronous finalization call from campaign-service: couples the services and needs its own
  retry and idempotency handling, which the event flow already provides.
- Editing or deleting fraudulent votes: destroys the audit trail.

## Consequences
- Finalization latency is grace + replication lag (seconds).
- Votes accepted between a manual END and its arrival in Voting Core are legitimate and are
  included in the final tally.
