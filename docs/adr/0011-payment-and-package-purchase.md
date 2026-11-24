# ADR-0011: Payment and vote package purchase

- Status: Accepted (decided, not implemented); open questions below are not decided
- Date: 2026-11-24

## Context
Credit is currently granted through a public `POST /v1/accounts/{id}/grants` call that records a payment
made elsewhere. The product now sells vote packages per event, so the system must take orders, receive
provider webhooks, and survive duplicated or out-of-order events. Chargebacks are imposed by card
networks: the merchant cannot refuse them, so a loss can occur even though the internal credit balance
must never go negative.

## Decision
- New Spring Boot service `payment-service` (schema `payment`) owns orders, provider integration,
  webhook events, reconciliation and chargeback debt.
- **Packages are campaign configuration.** campaign-service defines each package: `campaign_id`,
  `package_id`, price, currency, and the number of paid votes or credits. payment-service keeps no second
  price catalogue.
- Creating an order **snapshots the package price**. Order states: `PENDING → PAID | FAILED`;
  `PAID → REFUNDED (partial) | DISPUTED`.
- **Webhook intake:** verify the provider signature, deduplicate by provider event id, accept
  out-of-order events, and make every transition idempotent by `order_id`.
- On `PAID`, payment-service writes an outbox event `payment.PaymentConfirmed.v1`
  `{order_id, account_id, campaign_id, credits, amount, currency}` in the same transaction as the order
  transition. It reuses `OutboxWriter` / `OutboxRelay` from `platform-common` (credit-service has the relay
  disabled and no outbox table).
- credit-service consumes the event and performs a `GRANT` with reference `payment:<order_id>`, unique and
  idempotent ([ADR-0012](0012-credit-per-campaign-and-refunds.md)).
- **Chargeback:** payment-service records a **debt** for `(account, campaign)` and blocks further purchases
  by that account in that campaign until a new order settles the debt. The debt is never stored as a
  negative credit balance. Votes already accepted stand.
- The first provider is a fake adapter; a sandbox may follow. Real settlement is not in scope.
- payment-service follows [ADR-0013](0013-layered-code-structure.md), including an `ArchitectureTest`.

## Alternatives considered
- Payment keeps its own price catalogue: duplicates campaign configuration and lets prices drift.
- credit-service calls the provider: mixes balance ownership with provider integration.
- Negative credit balance to represent chargebacks: breaks the non-negative invariant and the
  reservation path.
- Synchronous grant call from payment to credit: couples availability; the outbox gives retries and
  idempotency.

## Consequences
- A new Kafka topic for payment events (name to be chosen when implemented) and a fourth Spring service;
  a paid order is spendable only after the credit consumer commits (eventual consistency).
- Reconciliation jobs are needed: orders stuck in `PENDING`, `PAID` orders without a GRANT, open debts.
- Tests: duplicate webhook grants once; out-of-order webhook converges; chargeback blocks purchase but
  keeps accepted votes; price snapshot survives a later price change.

## Open questions (not decided)
1. First provider: fake only, or a sandbox? Assumed fake first.
2. Legal gate: paid votes on prize campaigns are disabled by default; enabling requires legal review.
   Jurisdiction is not decided and Vietnam-specific rules were not verified.
3. Port for payment-service (proposal `:8084`).
