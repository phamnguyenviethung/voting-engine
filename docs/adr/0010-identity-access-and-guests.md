# ADR-0010: Identity, access policy and guests

- Status: Accepted (decided, not implemented); open questions below are not decided
- Date: 2026-11-24

## Context
Paid votes need a durable owner for balance, refunds and clawbacks. An email address is a weak
identity (one person, many emails), and a payment instrument is not identity either: Eurovision 2026
caps votes per payment method, and Reuters reported that some methods still allowed 30 votes per
person. Anonymous voting is attacked in practice: the 2009 Time 100 reader poll was gamed by scripts
that defeated reCAPTCHA. A guest quota is therefore a rate limit against honest users, not an
authoritative quota. Today `actor_id` comes from an unverified `X-Actor-Id` header.

## Decision
- New Spring Boot service `identity-service` (schema `identity`) owns accounts, credentials, PII,
  verification level, refresh tokens, guest identities, admin identities and signing keys. PII lives
  only there; voting and campaign never store it.
- It issues **short-lived JWTs**. voting-api verifies them **locally** with the JWKS (or the public
  key). There is **no synchronous call to identity per vote**. Revocation relies on a short access-token
  TTL plus refresh tokens.
- The verified token subject replaces `X-Actor-Id`; verified admin claims replace `X-Admin-Id`. The
  idempotency scope `(actor_id, campaign_id, operation, idempotency_key)` is unchanged, with `actor_id`
  now the subject.
- A **guest** is an anonymous actor issued by identity (`actor_type = GUEST`, opaque id, httpOnly cookie).
  Guests have free voting only where the campaign allows it.
- **Campaign access policy**, new versioned rule-set field `min_identity`: `GUEST | ACCOUNT |
  VERIFIED_ACCOUNT`. If `paid_vote_price > 0`, guests are blocked entirely, so every voter in a paid
  campaign is an account (chosen over "guests may vote free but not buy" to keep one identity model per
  paid campaign).
- Validation happens in campaign-service on write and is re-checked in voting-api from the snapshot.
  campaign-service validates rules with the same logic as Voting Core (architecture §5.5), so the Java
  and Go implementations must change together.
- The access policy is enforced before quota and credit checks.
- Errors: missing or invalid token → `401 UNAUTHENTICATED`; valid token but identity level too low →
  `403` with a new code (`ACCOUNT_REQUIRED` or `VERIFICATION_REQUIRED`).
- identity-service follows [ADR-0013](0013-layered-code-structure.md), including an `ArchitectureTest`.

## Alternatives considered
- Keep the gateway-set `X-Actor-Id`: no work, but voting would trust any caller and paid votes would
  have no owner.
- Synchronous token introspection per vote: simple revocation, but puts identity on the hot path.
- Email as identity: cheap, and bypassable with several addresses.
- Payment instrument as identity: circumvented by card-per-vote, as the Eurovision reports show.
- Guests may vote free in a paid campaign but not buy: two identity models in one campaign.

## Consequences
- A fourth Spring service and a new schema; key rotation and JWKS caching need tests (expired token,
  tampered token, rotation, guest blocked in a paid campaign).
- Revocation is bounded by the access-token TTL.
- Guest quota stays a rate limit, not an authority.
- Rules and snapshot contracts gain `min_identity`; Go and Java validation change together.

## Open questions (not decided)
1. Guest → account linking: keep or drop guest votes and quota on login? Recommendation: do not merge;
   guest votes stay with the guest id.
2. Minimum verification level for paid campaigns. Default assumed: `ACCOUNT`.
3. Access-token TTL and revocation approach.
4. Decree 147/2024 (phone or ID authentication) may not apply to a voting engine; check it before any
   eKYC. eKYC is out of scope.
5. Port for identity-service (proposal `:8083`).
