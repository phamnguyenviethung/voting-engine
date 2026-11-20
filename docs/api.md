# Votee — HTTP APIs

All services use snake_case JSON and the same error format:

```json
{ "error": { "code": "QUOTA_EXCEEDED", "message": "the voting quota for this period is exhausted" } }
```

Authentication is out of scope: `X-Actor-Id` identifies voters and `X-Admin-Id` administrators
(a gateway would set them from verified tokens).

## Voting Core (voting-api, public `:8080`)

### Cast a vote

`POST /v1/campaigns/{campaign_id}/votes` — headers `X-Actor-Id`, `Idempotency-Key`
(1–128 printable ASCII characters).

```json
{ "candidate_id": "0b6c…", "vote_count": 1, "vote_type": "FREE" }
```

`vote_count` defaults to 1, `vote_type` to `FREE`. `PAID` votes reserve
`paid_vote_price × vote_count` credits from the actor's credit account.

`201 Created`, only after the vote is committed:

```json
{
  "status": "ACCEPTED", "vote_id": "019a…", "campaign_id": "…", "candidate_id": "…",
  "vote_type": "PAID", "vote_count": 3, "points": 30, "accepted_at": "2026-12-01T10:00:00.123456Z",
  "campaign_snapshot_version": 4, "rule_set_version": 1
}
```

| Status | Code | Stored for the key? | Retry with the same key? |
|---|---|---|---|
| 400 | `INVALID_REQUEST`, `PAID_VOTING_UNAVAILABLE` | no | after fixing the request |
| 401 | `UNAUTHENTICATED` | no | — |
| 404 | `CAMPAIGN_NOT_FOUND`, `CANDIDATE_NOT_FOUND` | no | yes (the snapshot may not have arrived) |
| 409 | `CAMPAIGN_NOT_ACCEPTING_VOTES`, `CANDIDATE_NOT_ELIGIBLE`, `VOTE_COUNT_EXCEEDS_LIMIT`, `QUOTA_EXCEEDED`, `PAID_VOTING_DISABLED`, `INSUFFICIENT_CREDIT`, `ATTEMPT_ABANDONED` | **yes** | replays the same rejection; use a new key |
| 422 | `IDEMPOTENCY_KEY_REUSED` | — | no: same key, different payload |
| 429 | `RATE_LIMITED` (+ `Retry-After`) | no | yes, after the delay |
| 503 | `TEMPORARILY_UNAVAILABLE` | no | yes; a pending paid attempt is resumed |

Replays carry `Idempotent-Replayed: true` and the original status and body.

### Vote history

`GET /v1/me/votes?campaign_id={id}&limit={1..200}&cursor={next_cursor}` — newest first, keyset
pagination: `{ "votes": [...], "next_cursor": "…" | null }`.

### Rankings

`GET /v1/campaigns/{id}/ranking?kind=live&limit={1..200}` (default)

```json
{ "campaign_id": "…", "kind": "LIVE", "source": "redis",
  "standings": [ { "rank": 1, "candidate_id": "…", "points": 120, "vote_count": 118, "updated_at": "…" } ] }
```

Eventually consistent (typically < 1 s); ties share a rank; `source` is `redis` or `postgres`.

`GET /v1/campaigns/{id}/ranking?kind=final` — latest final tally version, `404 NOT_FINALIZED`
before finalization:

```json
{ "kind": "FINAL", "campaign_id": "…", "tally_version": 2, "ledger_watermark": 91234, "entry_count": 4120,
  "checksum": "e2bb51a0…", "reason": "correction: vote … invalidated: chargeback", "computed_at": "…",
  "standings": [ { "rank": 1, "candidate_id": "…", "points": 3, "vote_count": 3 } ] }
```

### Health

`GET /healthz` (process), `GET /readyz` (database).

## Voting Core internal API (`127.0.0.1:8090`)

| Endpoint | Caller | Purpose |
|---|---|---|
| `GET /internal/v1/vote-attempts/{attempt_id}/resolution` | credit-service | `{ "outcome": "CAPTURE" \| "RELEASE" \| "PENDING", "reason": … }` for an expired reservation |
| `POST /internal/v1/votes/{vote_id}/invalidate` `{ "reason": … }` | operators | correction; returns the ledger entry and, if finalized, the new tally version |
| `PUT /internal/v1/campaign-snapshots/{campaign_id}` | development only (`VOTEE_INTERNAL_API_ENABLED=true`) | seed a snapshot without campaign-service (used by `voting-load`) |
| `GET /metrics` | Prometheus | |

## campaign-service (`:8081`)

| Endpoint | Effect |
|---|---|
| `POST /v1/campaigns` | create a DRAFT: `name`, `starts_at`, `ends_at`, `timezone`, `rules`, `candidates` (names) |
| `GET /v1/campaigns/{id}` | campaign with candidates, rules, versions, final tally version/checksum |
| `GET /v1/campaigns/{id}/transitions` | audit trail |
| `POST /v1/campaigns/{id}/schedule` · `pause` · `resume` | lifecycle commands |
| `POST /v1/campaigns/{id}/end` `{ "reason" }` | end voting now (audited) |
| `POST /v1/campaigns/{id}/cancel` `{ "reason" }` | DRAFT, or SCHEDULED before start |
| `PUT /v1/campaigns/{id}/window` `{ "starts_at", "ends_at" }` | reschedule before start; afterwards only extend `ends_at` |
| `PUT /v1/campaigns/{id}/rules` `{ "rules" }` | new rule set version |
| `POST /v1/campaigns/{id}/candidates` `{ "name" }` | before start only |
| `POST /v1/campaigns/{id}/candidates/{candidate_id}/withdraw` | until voting closes |

Rules: `free_votes_per_period`, `free_votes_per_candidate_per_period` (optional), `quota_period`
(`DAY` in the campaign timezone or `CAMPAIGN`), `max_votes_per_request`, `free_vote_points`,
`paid_vote_price` (0 disables paid votes), `paid_vote_points`, `paid_votes_per_period`
(optional cap). Errors: `400 INVALID_REQUEST`, `409 INVALID_STATE`, `409 CONCURRENT_MODIFICATION`,
`404 NOT_FOUND`. ACTIVE/ENDED/FINALIZING transitions are driven by the scheduler.

## credit-service (`:8082`)

| Endpoint | Effect |
|---|---|
| `POST /v1/accounts/{account_id}/grants` `{ "amount", "payment_reference" }` | records a confirmed payment; idempotent by `payment_reference` (`422 PAYMENT_REFERENCE_REUSED` if reused for another grant) |
| `GET /v1/accounts/{account_id}` | `{ "account_id", "available", "reserved" }` |
| `GET /v1/accounts/{account_id}/ledger` | every balance change |
| `POST /internal/v1/reservations` `{ "reservation_key", "account_id", "amount", "ttl_seconds" }` | Voting Core only; `201` new, `200` existing, `409 INSUFFICIENT_CREDIT`, `422 RESERVATION_KEY_REUSED` |
| `GET /internal/v1/reservations/{id}` | reservation state |

The account id is the voter's actor id.
