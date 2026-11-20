# Vote Engine — Project Brief

## 1. Project Overview

Build a learning-oriented Voting Engine inspired by real-world online voting platforms.

The project focuses exclusively on the core voting domain and its supporting infrastructure. It is not intended to be a complete voting SaaS platform, CMS, or production-ready commercial product.

The primary objectives are:

- Understand and solve real-world voting system problems.
- Practice system design, domain modeling, distributed systems, and data consistency.
- Deliberately apply Go, Java Spring Boot, Kafka, PostgreSQL, and Redis.
- Build a maintainable architecture that can evolve as requirements become more complex.

**Communication requirement:** Always communicate with the user in Vietnamese. All source code, identifiers, comments, technical documentation, architecture documents, and project artifacts must be written in English.

## 2. Engineering Principles

Follow these principles throughout the project:

1. Problem-first design: understand the problem before selecting a solution.
2. Solution before technology: do not introduce technology without a concrete architectural reason.
3. Explicit consistency boundaries: distinguish strongly consistent operations from eventually consistent projections.
4. Domain-driven design: model business concepts and invariants instead of organizing everything around database tables.
5. Simplicity first: avoid unnecessary abstractions, infrastructure, and distributed transactions.
6. Reliability by design: consider retries, duplicate requests, partial failures, recovery, and reconciliation.
7. Testability: critical business rules and concurrency behavior must be testable.
8. Incremental implementation: build and validate the system in small, independently verifiable phases.

Do not introduce a microservice merely to demonstrate a technology.

## 3. Technology Direction

The following technologies are intentional candidates, not unconditional implementation requirements.

| Technology         | Intended responsibility                               | Learning objective                                                     |
| ------------------ | ----------------------------------------------------- | ---------------------------------------------------------------------- |
| Go                 | Voting Core                                           | Concurrency, API design, transaction handling                          |
| Java + Spring Boot | Complex business workflows such as Campaign or Credit | Spring ecosystem, dependency injection, transaction management         |
| Kafka              | Domain event distribution                             | Event-driven architecture, ordering, partitioning, replay, reliability |
| PostgreSQL         | Primary source of truth                               | ACID, isolation levels, locking, indexing                              |
| Redis              | Ranking acceleration and rate limiting                | Sorted sets, caching, atomic operations                                |
| React              | Optional demonstration client                         | Voting flow visualization and integration testing                      |

Technology selection must be justified by actual requirements and trade-offs.

Do not add a NoSQL database unless an identified access pattern or workload justifies it.

## 4. Core Domain Scope

Investigate and model the following concepts:

- Campaign
- Candidate
- Voting
- Vote
- Vote Ledger
- Voting Rules
- Voting Quota
- Credit Account
- Credit Ledger
- Ranking
- Domain Events
- Audit Records

These are conceptual starting points. Refine the domain model during investigation.

Important distinctions:

- A Vote represents a voting action.
- A Vote Ledger records changes to voting-related points or balances.
- A Credit represents the right to perform a paid voting action.
- A Ranking is a derived view of accepted votes.
- Payment and Credit are separate business concepts.

Do not assume that every concept requires its own service or database table.

## 5. Critical Business Invariants

The architecture must explicitly protect these invariants.

### Vote Acceptance

- A vote must never be accepted more than once due to request retries.
- A successful response must only be returned after the authoritative transaction commits.
- Invalid or expired campaigns must reject new votes.
- Quota limits must remain correct under concurrent requests.
- Accepted votes must be durably persisted.
- Vote history must be auditable.

### Idempotency

- Support client-provided idempotency keys.
- Scope keys appropriately by actor, campaign, and operation.
- Store a request fingerprint to detect reuse of the same key with a different payload.
- Retries must return the original result where appropriate.
- Idempotency records must be committed atomically with the vote.

### Concurrency and Quota

- Never enforce quota using an unsafe SELECT COUNT followed by INSERT.
- Investigate atomic conditional updates, unique constraints, locking, and transaction isolation.
- Identify potential hot rows and contention points.
- Define quota scopes explicitly, including actor, campaign, candidate, and time period where applicable.

### Credit

For paid voting, investigate a reservation-based workflow:

RESERVE → COMMIT VOTE → CAPTURE → COMPLETED

Failure handling must account for:

- Reservation failure.
- Vote rejection after reservation.
- Capture timeout.
- Duplicate capture requests.
- Recovery and reconciliation.
- Safe release or compensation.

Never release reserved credit when the final vote outcome is unknown.

### Campaign Lifecycle

Investigate a lifecycle such as:

DRAFT → SCHEDULED → ACTIVE ↔ PAUSED → ENDED → FINALIZING → FINALIZED

Define the exact acceptance semantics around campaign start and end times.

A campaign being ENDED is not necessarily equivalent to its ranking being FINALIZED.

### Ranking

Distinguish:

- Live Ranking: near-real-time and potentially eventually consistent.
- Final Ranking: finalized, auditable, and subject to controlled correction.

Ranking must be recoverable from authoritative voting records or a reliable event history.

### Reliability

Investigate:

- Transactional Outbox.
- Idempotent consumers.
- At-least-once event delivery.
- Retry policies.
- Dead Letter Queues.
- Event replay.
- Reconciliation.
- Projection rebuilding.

Do not assume Kafka provides magical end-to-end exactly-once processing.

## 6. Architectural Direction

Start by investigating whether a modular architecture with independently deployable workers is sufficient.

Potential architectural components include:

- Voting Core
- Campaign and Rules
- Credit Engine
- Ranking Projection
- Event Publisher
- Event Consumers

These are logical responsibilities, not predetermined microservices.

The Transactional Outbox pattern should be evaluated for reliable event publication.

PostgreSQL remains the authoritative source for vote acceptance, quota enforcement, idempotency, and any state that requires strong transactional guarantees.

Kafka is an event distribution mechanism, not the authority for vote validity.

Redis is an optimization and projection technology, not the authority for vote correctness.

If Go and Spring Boot components require cross-service workflows, explicitly design the state machine, idempotency, compensation, and recovery behavior.

## 7. Required Investigation Areas

Before implementation, investigate:

1. Vote acceptance under concurrent requests.
2. Idempotency and duplicate submission behavior.
3. Quota enforcement and contention.
4. Campaign lifecycle and time-boundary consistency.
5. Voting rule evaluation and extensibility.
6. Credit reservation and capture workflows.
7. Ranking projections and correction handling.
8. Transactional Outbox and Kafka consumer reliability.
9. Failure recovery and reconciliation.
10. Observability and performance testing.

For each area, document:

- Problem statement.
- Business invariants.
- Proposed solution.
- Alternative approaches.
- Trade-offs.
- Failure scenarios.
- Relevant design patterns.
- Testing strategy.

## 8. Implementation Roadmap

Do not implement everything at once.

### Phase 0 — Repository Investigation and Architecture

- Inspect the repository and existing implementation.
- Identify existing conventions, dependencies, and constraints.
- Identify missing project decisions.
- Produce a proposed architecture.
- Document domain boundaries and transaction boundaries.
- Propose a phased implementation plan.

### Phase 1 — Voting Core

- Establish the core domain model.
- Implement vote acceptance.
- Implement idempotency.
- Implement quota enforcement.
- Implement transactional persistence.
- Add concurrency and integration tests.

### Phase 2 — Event-Driven Foundation

- Introduce the Transactional Outbox.
- Integrate Kafka.
- Implement reliable event publishing.
- Implement idempotent consumers.
- Test duplicate delivery and recovery.

### Phase 3 — Spring Boot Business Workflows

- Implement selected business domains using Spring Boot.
- Prioritize Campaign/Rules and Credit workflows.
- Define service ownership and transactional boundaries.
- Implement reservation, capture, release, and reconciliation where applicable.

### Phase 4 — Ranking

- Build ranking projections.
- Introduce Redis where justified.
- Handle duplicate events and projection recovery.
- Implement live and final ranking semantics.

### Phase 5 — Reliability and Performance

- Test concurrent voting workloads.
- Test partial failures and service restarts.
- Validate event replay and reconciliation.
- Measure database contention.
- Establish observability and operational metrics.

React is optional and should only be introduced when a demonstration or end-to-end testing interface provides meaningful value.

## 9. AI Agent Working Rules

The AI agent must follow this workflow:

1. Investigate before modifying anything.
2. Never assume the repository is empty or that the proposed architecture has already been implemented.
3. Read existing documentation, source code, configuration, and tests.
4. Identify inconsistencies between the repository and this brief.
5. Present findings and architectural recommendations in Vietnamese.
6. Explain important trade-offs instead of silently making architectural decisions.
7. Ask for clarification only when a decision materially affects correctness or architecture.
8. Do not begin large-scale implementation before the architecture and initial scope are agreed upon.
9. Implement incrementally with tests.
10. Update technical documentation when architectural decisions change.

When proposing a design, distinguish clearly between:

- Confirmed requirements.
- Assumptions.
- Proposed decisions.
- Open questions.

Never invent requirements or claim that an implementation exists without verifying it.

## 10. Definition of Success

The project should demonstrate:

- Correct vote acceptance under concurrent requests.
- Reliable idempotency and quota enforcement.
- Auditable voting and credit operations.
- Reliable event publication and consumption.
- Recoverable ranking projections.
- Explicit consistency guarantees.
- Meaningful use of Go, Spring Boot, Kafka, PostgreSQL, and Redis.
- Clear architecture documentation and automated tests.

The primary success criterion is architectural correctness and demonstrated engineering understanding, not the number of technologies or services used.
