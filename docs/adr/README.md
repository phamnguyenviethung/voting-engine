# Architecture Decision Records

Each ADR records one decision: its context, the options considered and the consequences.
New ADRs copy [`0000-template.md`](0000-template.md).

| ADR | Decision |
|-----|----------|
| [0001](0001-system-decomposition.md) | System decomposition: Go voting core, two Spring services, Kafka, Postgres, Redis |
| [0002](0002-single-transaction-vote-acceptance.md) | Single-transaction vote acceptance in PostgreSQL |
| [0003](0003-idempotency.md) | Idempotency records committed with the vote |
| [0004](0004-quota-counters.md) | Quota enforcement with conditional counter upserts |
| [0005](0005-campaign-snapshot-and-time-semantics.md) | Campaign snapshot replication and time semantics |
| [0006](0006-paid-vote-reservation-saga.md) | Paid votes via credit reservation saga |
| [0007](0007-transactional-outbox.md) | Transactional outbox with polling relay |
| [0008](0008-ranking-projection.md) | Ranking as a recoverable projection |
| [0009](0009-finalization-and-corrections.md) | Finalization protocol and corrections |
| [0013](0013-layered-code-structure.md) | Layered code structure: domain, application, infrastructure |
