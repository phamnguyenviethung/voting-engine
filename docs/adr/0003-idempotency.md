# ADR-0003: Idempotency records committed with the vote

- Status: Accepted
- Date: 2026-11-20

## Context
Clients retry. Retries must not create duplicate votes and should return the original result.

## Decision
- `Idempotency-Key` header is required for vote commands.
- Table `voting.idempotency_record`, primary key
  `(actor_id, campaign_id, operation, idempotency_key)`, with `request_fingerprint`
  (SHA-256 of the canonical payload), `status` (`IN_PROGRESS` | `COMPLETED`), `outcome`
  (`ACCEPTED` | `REJECTED`), `rejection_code`, `vote_id`, `expires_at`.
- The outcome is stored instead of a serialized HTTP response; replays rebuild the response
  from the immutable vote row.
- `INSERT ... ON CONFLICT DO NOTHING` inside the vote transaction. Concurrent duplicates block
  on the unique index until the first transaction finishes, then read its result.
- Fingerprint mismatch → `422 Unprocessable Entity`.
- Every business rejection is stored and replayed: a key identifies one attempt whose outcome
  is final, even for time-dependent reasons (quota, paused campaign). Validation (`400`),
  unknown campaign/candidate (`404`), and infrastructure (`503`) errors are not stored.
  (Revised during Phase 1: storing only "deterministic" rejections was ambiguous, because a
  quota rejection today may succeed tomorrow.)
- Retention: 7 days. Paid votes use an explicit `PENDING` status (see ADR-0006).

## Alternatives considered
- Redis `SETNX` keys: not atomic with the vote commit.
- Separate idempotency transaction before the vote: creates an in-progress state and a crash
  window without benefit for free votes.

- Storing the HTTP response body: exact byte replay, but couples the schema to the API format.

## Consequences
- Idempotency table grows with traffic; a cleanup job deletes expired rows (Phase 2).
- Clients must generate a new key to retry after a business rejection.
