# ADR-0013: Layered code structure (domain, application, infrastructure)

- Status: Accepted
- Date: 2026-11-20

## Context
The services were correct but mixed layers. campaign-service had a rich `Campaign` aggregate,
but domain classes carried JPA annotations, the application service ran audit SQL next to use
case logic, and the controller passed domain lambdas into a generic `command` method.
credit-service was a transaction script: one `CreditService` held validation, the reservation
state machine, SQL and HTTP error codes. In voting-service the domain package was already pure,
but the cast-vote use case and the paid-vote saga lived inside the PostgreSQL adapter
(`pgstore`), which also called the credit client. Two more Spring services (identity, payment)
are planned and should start from one template.

## Decision
Every service is split into three layers with dependencies pointing inward:

- **Domain**: aggregates, entities, value objects, domain events, domain exceptions and
  repository ports. Plain code: no Spring, JPA, HTTP, Kafka or SQL. In Java the only allowed
  external type is `io.votee.platform.Uuid7`.
- **Application**: one method per use case. It loads aggregates through ports, calls domain
  methods and turns their results (domain events, outcomes) into side effects through outbound
  ports (clock, audit log, event publisher, external services). Java application services may
  use `@Transactional`; they are plain classes wired in `infrastructure/config`.
- **Infrastructure**: adapters. Inbound (HTTP controllers, Kafka listeners, schedulers) call
  application services. Outbound (JPA/JDBC repositories, outbox publishers, HTTP clients)
  implement ports. Adapters do not call each other.

Java packages: `domain/{model,event,exception,repository}`, `application[/port]`,
`infrastructure/{persistence,messaging,web,client,scheduling,config}`. campaign-service keeps a
separate JPA persistence model and maps it to the plain `Campaign` aggregate. In Go:
`internal/voting` (domain), `internal/voting/app` (use cases and ports `TxRunner`/`Tx`),
`internal/voting/pgstore` (adapter), plus the existing driving adapters.

**Invariants that need the database stay in the database.** The domain decides what a legal
change is; the repository port exposes an atomic operation that makes it so under concurrency
(`tryMoveToReserved` = `UPDATE … WHERE available >= :amount`, `transitionFromReserved` =
`UPDATE … WHERE state = 'RESERVED'`, quota upserts, `FOR UPDATE` row locks, `@Version`). No
balance or quota is ever loaded, changed in memory and saved.

Set-based read and maintenance operations (vote history, final tally computation, snapshot
replication, idempotency cleanup) stay as adapter methods behind interfaces declared by their
callers; there is no use-case logic to lift out of them.

The rules are enforced by tests: ArchUnit (`ArchitectureTest` in each Spring service) and an
import scan in Go (`voting-service/internal/archtest`).

## Alternatives considered
- **Keep JPA annotations on domain classes.** Less mapping code, but the domain then depends on
  the persistence model (lazy collections, no-arg constructors, `@Version` fields). Rejected to
  keep the domain testable and the example explicit; the mapper is small.
- **Load-modify-save credit aggregate with pessimistic locks.** Textbook DDD, but it moves the
  non-negative balance invariant from one conditional statement into application code plus a
  lock protocol. Rejected (see also the scope-change requirement that the balance invariant is
  enforced by conditional `UPDATE`).
- **Package by feature instead of by layer.** Each service is one bounded context with a handful
  of use cases, so a layer-first layout inside the service is easier to navigate.

## Consequences
- Use cases are unit-testable without a database: `app/service_test.go` runs the paid-vote saga
  on in-memory ports; `CampaignTest` and `ReservationTest` cover the domain.
- Contracts did not change: HTTP and Kafka payloads, SQL schemas and error codes are identical
  (credit-service has an HTTP contract test for this).
- More files and one mapper per JPA aggregate.
- identity-service and payment-service follow the same layout.
