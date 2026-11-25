# ADR-0011: Payment and vote package purchase

- Status: Accepted. Implemented in payment-service, campaign-service (packages) and credit-service (consumer) on 2026-11-24. Questions left open by the scope change are answered at the end
- Date: 2026-11-24

## Context
Credit used to be granted through a public `POST /v1/accounts/{id}/grants` call that recorded a payment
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

## Implementation notes
- A webhook is recorded by `(provider, event_id)` before anything else, in the same transaction that locks the order
  and applies the transition, so a duplicate (also a concurrent one) is a no-op and an event for an unknown order
  rolls back without keeping its id. Transitions come from one pure function (`OrderPlan`): any arrival order of
  success, failure and dispute, with duplicates, ends in the same state with one confirmation and at most one debt.
- A dispute opens a debt equal to the order amount. The credit the order granted is not clawed back: votes already
  accepted stand, and an operator can refund the unspent part (`POST /internal/v1/orders/{id}/refund`).
- "Settled by a new order" is implemented as a **settlement order** for the debt amount: it grants no credit, and
  when it is paid the debt is settled and purchases are possible again. This is an interpretation, not a quote of
  the product decision; the alternative (any new purchase settles the debt) would let a chargeback be paid back
  with credit the buyer then keeps.
- The fake provider signs webhooks with HMAC-SHA256 over the raw body. Reconciliation compares `PENDING` orders with
  the provider and goes through the webhook path with a synthetic event id.
- The provider call that creates the checkout URL happens inside the order transaction. That is acceptable for a
  provider that only builds a URL; a real adapter that calls out should create the order first and the charge after.
- Prices are minor currency units; `payment.PaymentConfirmed` is keyed by campaign and routed to
  `votee.payment.payment-events.v1`.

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

## Decisions on the questions the scope change left open (2026-11-24)
1. **Provider: fake only.** Webhooks are signed with HMAC-SHA256 over the raw body. A sandbox provider is a new
   adapter behind `PaymentProvider`; the domain, the outbox event and the credit side do not change. Choosing
   the provider is deferred until real checkout is wanted.
   *Amendment (2026-11-25):* SePay's **sandbox** is now a second adapter (`SepayPaymentProvider`, Payment Gateway),
   selected with `votee.payment.provider=sepay`; the fake stays the default. Its checkout is a signed form
   (`checkout_method`, `checkout_fields` on the order), its IPN is verified by the `X-Secret-Key` header, and a payment
   for another amount than the order's is recorded but never confirms the order (`amount_mismatch`). No production
   host is configured; choosing a production provider is still deferred.
2. **Legal gate: a policy, not a feature of the system.** Paid votes on campaigns that award prizes must stay
   disabled until a legal review has been done, and the jurisdiction has not been decided (Vietnam-specific
   rules were not verified). **Nothing in the code enforces this**: campaign-service has no notion of a prize
   campaign and will accept `paid_vote_price > 0` on any campaign. Operators must not enable paid votes on
   a prize campaign before the review. If enforcement becomes necessary, the place for it is the rule-set
   validation in campaign-service (a `prize_campaign` flag refused together with `paid_vote_price > 0`
   unless a configuration switch allows it); it is not built.
3. **Port: `:8084`.**
