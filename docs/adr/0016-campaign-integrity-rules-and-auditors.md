# ADR-0016: Minimum account age, ranking freeze and auditors

- Status: Accepted. Implemented in identity-service, platform-common, campaign-service and voting-api (2026-11-25)
- Date: 2026-11-25

## Context
ADR-0015 made a fake account cost a mailbox, and a verified one a phone. Two common attacks on award-show votes
remain cheap:

- **Account farms registered just before the end.** The free quota is per account, so accounts created minutes
  before the close add votes when they matter most and are seen least.
- **A live ranking as a target.** A public ranking that updates every second tells a vote farm exactly how many votes
  it needs and when. It also turns the last minutes into a race that rewards automation.

Fraud is handled after the fact by invalidating votes (ADR-0009). Until now there was no role that could read what
was invalidated, why, and how the final tally changed, without also being able to run campaigns.

## Decision
- **Minimum account age**, a new versioned rule `min_account_age_seconds` (0 = none, at most one year):
  - identity-service adds the claim `acct_created_at` (seconds since the epoch) to account tokens. voting-api
    compares it with the database clock inside the vote decision, so there is still no call to identity per vote
    (ADR-0010).
  - A token without the claim counts as too new (fail closed). Tokens live 15 minutes, so a refresh fixes it.
  - Answer `403 ACCOUNT_TOO_NEW`. Like the other access-policy answers it is not stored under the idempotency key: a
    later retry with the same key may succeed.
  - The rule needs `min_identity` above `GUEST`, because a guest has no account age. campaign-service and voting-api
    both reject the combination, and the database has a check constraint for it.
- **Ranking freeze**, a new versioned rule `ranking_freeze_seconds` (0 = never, at most 30 days):
  - From `ends_at - ranking_freeze_seconds` until its official final tally exists, the public `kind=live` ranking answers
    `kind: FROZEN`: the ledger as it stood at the freeze instant. Votes are still accepted and counted.
  - It is computed once, by the first read after **the same closing barrier finalization uses**: the freeze instant
    plus 10 seconds, which is longer than the 5-second vote transaction timeout. By then every vote accepted before
    the instant has committed. Until the barrier the answer is `503 RANKING_FREEZING` with `Retry-After`.
  - The frozen ranking is stored append-only in `voting.frozen_ranking_run` / `voting.frozen_ranking`, keyed by the
    freeze instant. Concurrent first reads serialize on the run's primary key and compute it once. Extending
    `ends_at` (allowed while active) moves the instant and gives a new frozen ranking.
  - Auditors and administrators still get the live ranking.
- **Auditors.** A new role `AUDITOR`, granted by an operator like `ADMIN`:
  - platform-common gains `votee.auth.read-roles`: a caller with such a role may make `GET` requests where
    `required-role` is otherwise needed. campaign-service sets it to `AUDITOR`.
  - voting-api adds `GET /v1/audit/campaigns/{id}/tallies` (every final tally version with watermark, checksum and
    reason) and `GET /v1/audit/campaigns/{id}/invalidations` (ledger order, paged), for `AUDITOR` or `ADMIN`.
  - The ledger entry of an invalidation now stores its reason. Before, the reason lived only in the event and in the
    corrected tally's reason. A check constraint allows a reason on invalidations only.

## Alternatives considered
- **Look up the account age in identity on each vote:** exact, but puts identity back on the hot path.
- **Freeze by computing from the ledger on every read:** no stored state, but a full ledger scan per ranking request
  at the busiest moment.
- **Freeze by stopping the projection:** the projection also serves operators and recovery, and stopping it would
  break the live view for auditors.
- **Hide the ranking entirely near the end:** simpler, but users lose the last state they could see. A frozen ranking
  keeps the suspense without inventing numbers.
- **Auditor endpoints on campaign-service:** invalidations and tally versions are Voting Core's data. Copying them
  would create a second source.

## Consequences
- Rules and the snapshot contract gain two optional fields. Go and Java validation change together, and the
  database has check constraints for both.
- The ranking endpoint makes one extra small query per request, to check whether the campaign is frozen.
- The official final tally ends the freeze (with a review period, certification does; ADR-0017).
- Old tokens are refused in campaigns with a minimum age until they are refreshed.
