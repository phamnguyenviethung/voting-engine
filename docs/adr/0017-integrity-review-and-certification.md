# ADR-0017: Integrity review and certified results

- Status: Accepted. Implemented in voting-service (integrity schema, voting-api, voting-worker) and campaign-service (2026-11-25)
- Date: 2026-11-25
- Decisions taken with the user: the review context is a Go worker inside voting-service; invalidated paid votes are
  not refunded; a review period precedes the official result; votes are never shadow-banned.

## Context
Votes can be invalidated after the fact (ADR-0009), but nothing found the votes worth invalidating. Low-and-slow
attacks pass every synchronous check: many accounts that vote a little each, scheduled scripts, account cohorts
registered just before the end, or one network that hosts a whole farm. Spotting them needs a view across many votes,
which the vote transaction cannot have. Two more things were missing:

- Results become FINALIZED about 10 seconds after the end. A fraud found later becomes a public correction.
- Returning `201` for a vote that is secretly worth nothing (a shadow ban) was rejected: it breaks the guarantee that
  a success means the vote is stored and counted, makes the quota and history APIs lie, and takes money for paid votes
  without delivering them.

## Decision
- **Signals in the vote transaction.** voting-api derives pseudonymous signals from each vote request:
  - `network_key`: HMAC-SHA256 with `VOTEE_SIGNALS_KEY` of the client's IPv4 /24 or IPv6 /64, truncated to 128 bits.
  - `user_agent_family`: chrome, safari, firefox, edge, curl, script, other or none.
  - The actor type and the token's `acct_created_at`.

  The client address comes from `VOTEE_CLIENT_IP_HEADER`, using the last entry, which the gateway appended. Signals
  are written as `voting.VoteSignalsRecorded.v1` in the same outbox transaction as the vote, on their own topic
  `votee.voting.vote-signals.v1`. `VoteAccepted.v1` and its consumers are unchanged. Signals never take part in the
  decision or in the idempotency fingerprint. Without a key, voting-api records none.
- **Integrity schema in voting-service.** `voting-worker integrity-ingest` stores the signals in
  `integrity.vote_signal`, idempotent by `vote_id`. `voting-worker integrity-scan` runs the detectors every minute
  (default 5) over campaigns with recent votes and purges signals older than 90 days. Cases keep their evidence, so a
  decision stays explainable after its signals are gone.
- **Detectors open cases; people decide.** Four rules, written as SQL, upsert `integrity.review_case` keyed by
  `(campaign, rule, subject)`, with a 0–100 score that orders the queue:

  | Rule | Finds | Default thresholds |
  |---|---|---|
  | `NETWORK_CONCENTRATION` | ≥ 10 actors on one network giving ≥ 90 % of the points to one candidate | members: those actors |
  | `REGULAR_INTERVAL` | an actor with ≥ 9 gaps, mean gap ≥ 5 s, coefficient of variation < 0.1 | member: the actor |
  | `NEW_ACCOUNT_COHORT` | ≥ 10 accounts registered in the same 10-minute bucket, first vote within 1 h of registering, ≥ 90 % to one candidate | members: those accounts |
  | `CANDIDATE_SHARE_SPIKE` | a candidate's share of a 5-minute window ≥ 0.2 above its median share with a robust z-score (MAD) ≥ 5 | informational, no members |
  | `HOSTING_NETWORK` (ADR-0018) | ≥ 3 actors voting from one hosting provider's ASN | members: those actors |

  Shares, not counts: a broadcast that sends everyone voting lifts every candidate. A later scan refreshes OPEN cases
  and never touches decided ones. Nothing is invalidated automatically: without labeled data no threshold is precise
  enough, and a fan club voting together from one office or one carrier NAT looks like a farm.
- **Decisions.**
  - `POST /internal/v1/integrity/cases/{id}/decision` with `CONFIRM` or `DISMISS`, a reason and the reviewer, on
    voting-api's internal listener.
  - `CONFIRM` invalidates every vote the case's members cast in the campaign, free and paid. It goes through the
    ordinary audited invalidation, so Voting Core stays the only authority on validity. Batches of up to 500 votes
    each produce one corrected final tally version, instead of one version per vote.
  - Invalidations run before the case is closed, so a decision that fails halfway leaves the case OPEN and can be
    repeated. A second decision gets `409 CASE_ALREADY_DECIDED`.
  - Paid credit is not refunded, as for every invalidation (ADR-0009). Refunds stay a separate operator process.
  - Auditors read the queue at `GET /v1/audit/campaigns/{id}/cases`.
- **Certified results.** A new versioned rule `review_period_seconds` (0–30 days) and a status `CERTIFIED`:
  - campaign-service records `finalized_at` with the first final tally. Its scheduler moves `FINALIZED → CERTIFIED`
    once `finalized_at + review_period_seconds` has passed.
  - Corrections during the review produce new tally versions without restarting the review. Corrections after
    certification keep `CERTIFIED` and are audited.
  - Until the result is official (any final tally without a review period, from `CERTIFIED` with one), voting-api answers
    `kind=final` with `409 RESULT_UNDER_REVIEW` for the public. Auditors and administrators see the tally with
    `official: false`. A ranking freeze (ADR-0016) lasts until the result is official.
  - Without a review period nothing changes: `FINALIZED` is final.

## Alternatives considered
- **Shadow ban:** see Context.
- **A separate Spring integrity-service:** a fifth Spring service with its own copy of the votes. The detectors are
  set-based SQL next to data voting-service already owns, and decisions must go through Voting Core's invalidation
  anyway.
- **Automatic invalidation above a score:** fast, but the score has no calibration, and a false positive cancels
  real fans' votes in public.
- **Add the signals to `VoteAccepted`:** would change a contract that ranking and credit consume, and would keep
  pseudonymous data on the main vote topic, which has a longer retention.
- **Store raw addresses for better clustering:** personal data, with a legal basis and retention to defend
  (Decree 13/2023 and the 2025 Personal Data Protection Law; to be checked before any production use). The keyed
  network hash is enough for these detectors.
- **Device fingerprints:** the client chooses them, so a script gets a fresh one per request.

## Consequences
- New schema `integrity` (created by `deploy/postgres/init` for new volumes). An existing development volume needs
  `CREATE SCHEMA integrity AUTHORIZATION voting_service` once, as superuser, before migrating.
- Two new workers and a topic with its DLQ. `VOTEE_SIGNALS_KEY` is a secret; rotating it unlinks old network keys from
  new ones.
- Status `CERTIFIED` and rule `review_period_seconds` in Java, Go, the snapshot contract and both databases.
- A confirmed case on a big network invalidates many votes in one decision. The reviewer sees `member_count` and the
  evidence first.
