# Votee — HTTP APIs

All services use snake_case JSON and the same error format:

```json
{ "error": { "code": "QUOTA_EXCEEDED", "message": "the voting quota for this period is exhausted" } }
```

## Authentication

**Today (implemented):** there is no token verification. `X-Actor-Id` identifies voters and
`X-Admin-Id` administrators; a gateway would set them from verified tokens.

**Planned** ([ADR-0010](adr/0010-identity-access-and-guests.md)); sections marked *(planned)* below
describe the target API and their field names are proposals:

- Callers send `Authorization: Bearer <JWT>`. identity-service signs short-lived access tokens;
  voting-api verifies them **locally** with the JWKS (or public key). There is no call to identity per
  vote. The token subject replaces `X-Actor-Id`; verified admin claims replace `X-Admin-Id`.
- A **guest** is an anonymous actor issued by identity (`actor_type = GUEST`, opaque id, httpOnly
  cookie). Guests may vote free only where the campaign allows it; never in a campaign with
  `paid_vote_price > 0`.
- Access policy: the campaign rule `min_identity` is `GUEST | ACCOUNT | VERIFIED_ACCOUNT`.
- Errors: missing or invalid token → `401 UNAUTHENTICATED`; valid token but identity level too low →
  `403 ACCOUNT_REQUIRED` or `403 VERIFICATION_REQUIRED` (names proposed). The token TTL and the
  revocation approach are an open question.

## Voting Core (voting-api, public `:8080`)

### Cast a vote

`POST /v1/campaigns/{campaign_id}/votes` — headers `X-Actor-Id` *(planned: `Authorization: Bearer`
instead)*, `Idempotency-Key` (1–128 printable ASCII characters).

```json
{ "candidate_id": "0b6c…", "vote_count": 1, "vote_type": "FREE" }
```

`vote_count` defaults to 1, `vote_type` to `FREE`. `PAID` votes reserve
`paid_vote_price × vote_count` credits from the actor's credit account *(planned: the account's
balance **for this campaign**)*. *(Planned)* The access policy is checked before quota and credit.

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
| 401 | `UNAUTHENTICATED` (missing actor today; *planned:* missing, expired or invalid token) | no | — |
| 403 *(planned)* | `ACCOUNT_REQUIRED`, `VERIFICATION_REQUIRED` (identity below the campaign's `min_identity`; guests in a paid campaign) | no | after signing in or verifying |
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

*(Planned)* The rule set gains `min_identity` (`GUEST | ACCOUNT | VERIFIED_ACCOUNT`). A rule set with
`paid_vote_price > 0` and `min_identity = GUEST` is rejected with `400 INVALID_REQUEST`. The default for
paid campaigns is an open question (proposal: `ACCOUNT`).

### Vote packages *(planned)*

Packages are campaign configuration; payment keeps no second price catalogue. Paths and fields are proposals.

| Endpoint | Effect |
|---|---|
| `POST /v1/campaigns/{id}/packages` `{ "name", "price", "currency", "credits" }` | define a package (`package_id` returned) |
| `GET /v1/campaigns/{id}/packages` | list packages (read by clients and by payment-service when creating an order) |
| `PUT /v1/campaigns/{id}/packages/{package_id}` | change a package; existing orders keep their price snapshot |

## credit-service (`:8082`)

Balances are per **(account, campaign)** ([ADR-0012](adr/0012-credit-per-campaign-and-refunds.md)); credit bought
for one campaign can never be spent in another. `available >= 0` and `reserved >= 0` always hold.

| Endpoint | Effect |
|---|---|
| `POST /v1/accounts/{account_id}/campaigns/{campaign_id}/grants` `{ "amount", "payment_reference" }` | **Interim, public.** Records a confirmed payment; idempotent by `payment_reference` (`422 PAYMENT_REFERENCE_REUSED` if reused for another account, campaign or amount). Removed when payment-service delivers grants (see below) |
| `GET /v1/accounts/{account_id}/campaigns/{campaign_id}` | `{ "account_id", "campaign_id", "available", "reserved" }`; `404` if the account has no balance in that campaign |
| `GET /v1/accounts/{account_id}/campaigns/{campaign_id}/ledger` | every balance change of that balance |
| `POST /internal/v1/reservations` `{ "reservation_key", "account_id", "campaign_id", "amount", "ttl_seconds" }` | Voting Core only; `201` new, `200` existing, `409 INSUFFICIENT_CREDIT`, `422 RESERVATION_KEY_REUSED` (same key, other account, campaign or amount), `400` without `campaign_id` |
| `GET /internal/v1/reservations/{id}` | reservation state |
| `POST /internal/v1/refunds` `{ "order_id" }` | Refund of the unspent credit of a paid order (called by payment-service). `200` `{ "order_id", "account_id", "campaign_id", "granted", "refunded", "created" }`; `404 GRANT_NOT_FOUND` |

The account id is the voter's actor id.

### Refunds

The order id is the payment reference of the grant (`payment:<order_id>`). The refund is
`min(credits granted by the order, current available balance)`: reserved and spent credit is not
refundable, and the debit is one conditional statement, so the balance never goes negative. Each order has
**one** refund decision, recorded as a `REFUND` ledger entry with reference `refund:<order_id>`: repeating the
call (or a concurrent call) returns the same amount with `created: false`, and credit released later is not
refunded retroactively. `refunded` may be `0` when everything was spent. Which grant a spend is attributed to
(FIFO per account and campaign) is still an open question; the formula above does not depend on it.

### Grants *(planned)*

Once payment-service exists there is **no public grant endpoint**: credit-service consumes
`payment.PaymentConfirmed.v1 {order_id, account_id, campaign_id, credits, amount, currency}` and performs a
`GRANT` with reference `payment:<order_id>`. The ledger's unique `(entry_type, reference)` makes redelivery a
no-op.

## identity-service (*planned*, proposed `:8083`) — [ADR-0010](adr/0010-identity-access-and-guests.md)

| Endpoint | Effect |
|---|---|
| `POST /v1/accounts` | register an account (credentials, PII stay in `identity`) |
| `POST /v1/auth/login` · `POST /v1/auth/refresh` · `POST /v1/auth/logout` | access token (short-lived JWT) and refresh token |
| `POST /v1/auth/guest` | issue a guest identity (`actor_type = GUEST`, opaque id, httpOnly cookie) |
| `GET /.well-known/jwks.json` | public keys; voting-api and other services verify tokens locally and refresh on `kid` miss |
| `GET /v1/accounts/me` | the caller's account and verification level |

Token claims (proposed): `sub`, `actor_type` (`GUEST | ACCOUNT | ADMIN`), `identity_level`, `exp`, `kid`.
Open: access-token TTL, revocation approach, guest-to-account linking (recommendation: do not merge; guest
votes stay with the guest id).

## payment-service (*planned*, proposed `:8084`) — [ADR-0011](adr/0011-payment-and-package-purchase.md)

| Endpoint | Effect |
|---|---|
| `POST /v1/orders` `{ "campaign_id", "package_id" }` | create an order for the authenticated account; snapshots the package price. `409 PURCHASE_BLOCKED` while a chargeback debt is open for `(account, campaign)` |
| `GET /v1/orders/{order_id}` | order state: `PENDING`, `PAID`, `FAILED`, `REFUNDED`, `DISPUTED` |
| `POST /v1/webhooks/{provider}` | provider callback: signature verified, deduplicated by provider event id, out-of-order tolerant, idempotent per `order_id`. A fake provider comes first |
| `GET /v1/accounts/me/debts` | open chargeback debts per campaign |

On `PAID` the service writes `payment.PaymentConfirmed.v1` to its outbox. Real settlement with a provider
is not in scope.
