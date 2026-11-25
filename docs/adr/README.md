# Architecture Decision Records

Each ADR records one decision: its context, the options considered and the consequences.
New ADRs copy [`0000-template.md`](0000-template.md).

| ADR | Decision |
|-----|----------|
| [0001](0001-system-decomposition.md) | System decomposition: Go voting core, four Spring services (two planned), Kafka, Postgres, Redis |
| [0002](0002-single-transaction-vote-acceptance.md) | Single-transaction vote acceptance in PostgreSQL |
| [0003](0003-idempotency.md) | Idempotency records committed with the vote |
| [0004](0004-quota-counters.md) | Quota enforcement with conditional counter upserts |
| [0005](0005-campaign-snapshot-and-time-semantics.md) | Campaign snapshot replication and time semantics |
| [0006](0006-paid-vote-reservation-saga.md) | Paid votes via credit reservation saga |
| [0007](0007-transactional-outbox.md) | Transactional outbox with polling relay |
| [0008](0008-ranking-projection.md) | Ranking as a recoverable projection |
| [0009](0009-finalization-and-corrections.md) | Finalization protocol and corrections |
| [0010](0010-identity-access-and-guests.md) | Identity, access policy and guests (decided, not implemented) |
| [0011](0011-payment-and-package-purchase.md) | Payment and vote package purchase (decided, not implemented) |
| [0012](0012-credit-per-campaign-and-refunds.md) | Credit per campaign, non-negative balance and refunds (decided, not implemented) |
| [0013](0013-layered-code-structure.md) | Layered code structure: domain, application, infrastructure |
| [0014](0014-api-gateway.md) | API gateway: one public origin, allowlist routing, edge policies |
| [0015](0015-identity-verification-and-abuse-limits.md) | Identity verification (email, phone) and abuse limits |
| [0016](0016-campaign-integrity-rules-and-auditors.md) | Minimum account age, ranking freeze and auditors |
| [0017](0017-integrity-review-and-certification.md) | Integrity review (signals, detectors, cases) and certified results |
| [0018](0018-asn-and-proof-of-work.md) | ASN lookup and proof of work for risky vote requests |
