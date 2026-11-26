# ADR-0006: Paid votes via credit reservation saga

- Status: Accepted
- Date: 2026-11-20

## Context
Credit lives in credit-service. A paid vote must not consume credit unless accepted, and
reserved credit must never be released while the vote outcome is unknown.

## Decision
Voting Core orchestrates RESERVE (sync HTTP) → COMMIT VOTE (local transaction) → CAPTURE (async
event) → COMPLETED. `vote_attempt` states: `PENDING_RESERVATION`, `RESERVED`, `ACCEPTED`,
`REJECTED`, `ABANDONED`. `reservation_key = attempt_id`. credit-service never auto-releases on TTL;
it asks Voting Core's resolution endpoint, which returns a definitive outcome (fixing
`ABANDONED` atomically when needed). `ABANDONED` is terminal: a client retry replays it and
must use a new idempotency key. A non-authoritative pre-check runs before RESERVE to avoid
reserve/release churn for requests that would obviously be rejected. See architecture §5.6 for the failure table.

Implementation notes: reservation TTL 10 min; attempts are abandoned after 2 min (well above
the 2 × 3 s reservation call); credit-service rechecks pending reservations every 30 s; the
price is fixed when the attempt is created.

## Alternatives considered
- Atomic debit inside the vote transaction: simplest and strictly consistent; rejected to keep
  the cross-service workflow learning objective.
- credit-service as orchestrator: it would need vote rules and quota knowledge it does not own.
- Async reserve via Kafka request/reply: worse client latency and more states for a user-facing call.

## Consequences
- Extra states, a sweeper, a resolution endpoint, and reconciliation jobs.
- Accepted paid votes are captured eventually, not synchronously.

## Amendment 2026-11-24
Credit scope becomes per campaign: the reservation, balance and ledger are keyed by
`(account_id, campaign_id)`, and Voting Core passes `campaign_id` when it reserves. The saga itself
(reserve, commit vote, capture, release, resolution endpoint) is kept unchanged. See
[ADR-0012](0012-credit-per-campaign-and-refunds.md). Not yet implemented.

## Amendment 2026-11-26
- **Access policy that changes after the reservation.** If Txn B finds that the campaign's access rules no longer allow
  the caller (before this, the error rolled the attempt back to pending and held the credit until the sweeper ran), the
  attempt is rejected for good with `ACCESS_DENIED`, `CreditReleaseRequested` is written in the same transaction and a
  retry replays the rejection (`409`). Before the reservation the same denial stays a `403` that stores nothing.
- **A failing credit-service.** The reserve call goes through a bulkhead (default 128 reservations in flight) and a
  circuit breaker (opens after 5 failed calls in a row, for 10 s, then one probe call). A call refused by either gets
  `503 CREDIT_UNAVAILABLE` with `Retry-After` at once and sends nothing. The attempt stays pending like any unknown outcome,
  so the same key resumes it. A 409 or another answer counts as a working service; free votes never use credit-service.
  Settings: `VOTEE_CREDIT_MAX_IN_FLIGHT`, `VOTEE_CREDIT_BREAKER_FAILURES`, `VOTEE_CREDIT_BREAKER_OPEN`.
