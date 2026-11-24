# ADR-0010: Identity, access policy and guests

- Status: Accepted. Implemented in identity-service, platform-common (token verification), voting-api and campaign-service (2026-11-24). Open questions below are not decided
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

## Implementation notes
- Tokens are RS256 JWTs (`iss` `votee-identity`, `aud` `votee`, `actor_type`, `identity_level`, `roles`). The
  JWKS lists the active key and retired keys until their overlap window ends; verifiers cache it for 5 minutes
  and re-read it, at most every 10 seconds, when a token names an unknown key id. A failed refresh keeps the old
  keys, so an identity outage does not stop voting.
- Access tokens last 15 minutes and refresh tokens 30 days (both configurable); refresh tokens are single-use,
  stored as SHA-256 hashes, and a replayed token revokes its family. Logout revokes the family.
- A guest cookie holds a 128-bit random id; an id identity never issued is ignored. Guests have no refresh token.
- Administrators are accounts with the `ADMIN` role claim; campaign-service requires it on every endpoint and
  records the verified subject in the audit trail. The development administrator comes from
  `votee.identity.bootstrap-admin-*`.
- Signing keys are kept in the identity database for development; a deployment would use a KMS or HSM.
- The 403 for a too-weak identity is not stored under the idempotency key: it is raised before the vote
  transaction commits anything.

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
1. Guest → account linking: keep or drop guest votes and quota on login? Implemented default, matching the
   recommendation: no merge; guest votes stay with the guest id.
2. Minimum verification level for paid campaigns. Implemented default: `ACCOUNT` (a campaign may require
   `VERIFIED_ACCOUNT`; nothing yet sets that level automatically).
3. Access-token TTL and revocation approach. Implemented: 15 minutes plus rotating refresh tokens; the value is
   a configurable placeholder.
4. Decree 147/2024 (phone or ID authentication) may not apply to a voting engine; check it before any
   eKYC. eKYC is out of scope.
5. Port for identity-service: `:8083` is used; confirm against your local setup.
