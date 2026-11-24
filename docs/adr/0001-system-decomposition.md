# ADR-0001: System decomposition

- Status: Accepted
- Date: 2026-11-20

## Context
The project must apply Go, Spring Boot, Kafka, PostgreSQL, and Redis meaningfully without
creating microservices only to demonstrate technology.

## Decision
- Go module `voting-service` with two deployables: `voting-api` and `voting-worker`.
- Spring Boot services sharing only infrastructure code (`platform-common`): `campaign-service` and
  `credit-service` (implemented), and `identity-service` and `payment-service` (decided on 2026-11-24,
  not implemented; see ADR-0010 and ADR-0011).
- One PostgreSQL instance with one schema per context (`voting`, `ranking`, `campaign`,
  `credit`, and planned `identity`, `payment`). A service writes only to its own schema.
- Kafka for domain events; Redis for live ranking and rate limiting.
- voting-api serves internal endpoints (attempt resolution, corrections, metrics) on a separate
  loopback listener.

## Alternatives considered
- Single Spring Boot application with campaign and credit modules: fewer deployables, but the
  user chose separate services to practice independent ownership.
- Credit inside Voting Core with atomic debit: simpler and strictly consistent, but removes
  the cross-service reservation workflow that is a learning objective.
- Campaign owned by Voting Core: strongly consistent campaign checks, but leaves Spring Boot
  with no lifecycle/workflow domain.

## Consequences
- Cross-service flows (campaign replication, paid votes, finalization) need sagas, outbox,
  idempotent consumers, and reconciliation.
- Five processes to run locally; Docker Compose and a Makefile keep this manageable.
- Amendment 2026-11-24: with identity-service and payment-service there are four Spring services plus
  Go, Kafka, PostgreSQL and Redis. The extra operational cost is accepted. Auth, payment and user
  management are no longer out of scope.
