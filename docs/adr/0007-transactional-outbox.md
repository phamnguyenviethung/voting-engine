# ADR-0007: Transactional outbox with polling relay

- Status: Accepted
- Date: 2026-11-20

## Context
Events must be published if and only if the business transaction commits. Kafka does not
provide end-to-end exactly-once across PostgreSQL and consumers.

## Decision
Each service writes `outbox_event` rows in its business transaction. A relay polls with
`FOR UPDATE SKIP LOCKED`, produces with an idempotent producer (`acks=all`), then marks rows
published. Consumers deduplicate in the same transaction as their side effects (by `event_id`,
or by the business fact id when one exists, see ADR-0008) and commit offsets after that.
Only poison records go to `<topic>.dlq`; transient failures are retried until they succeed.

## Alternatives considered
- Debezium CDC: commit-ordered and no polling, but adds Kafka Connect infrastructure.
- Dual write to DB and Kafka: loses events on partial failure.

## Consequences
- At-least-once delivery; duplicates are expected and handled.
- Polling latency (tunable; LISTEN/NOTIFY can be added later).
