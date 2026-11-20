# ADR-0001: System decomposition

- Status: Accepted
- Date: 2026-11-20

## Context
The project must apply Go, Spring Boot, Kafka, PostgreSQL, and Redis meaningfully without
creating microservices only to demonstrate technology.

## Decision
- Go module `voting-service` with two deployables: `voting-api` and `voting-worker`.
- Two Spring Boot services: `campaign-service` and `credit-service`, sharing only
  infrastructure code (`platform-common`).
- One PostgreSQL instance with one schema per context (`voting`, `ranking`, `campaign`,
  `credit`). A service writes only to its own schema.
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
