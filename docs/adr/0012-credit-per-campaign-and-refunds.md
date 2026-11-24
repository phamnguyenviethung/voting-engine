# ADR-0012: Credit per campaign, non-negative balance and refunds

- Status: Accepted. Implemented in credit-service and Voting Core's reservation call; grants come only from `PaymentConfirmed` (2026-11-24). Questions left open by the scope change are answered at the end
- Date: 2026-11-24

## Context
A platform that sells vote packages per event does not give users a shared wallet across events:
purchased votes belong to one campaign. credit-service used to key balances by `account_id` only, and a
public grants endpoint let any caller add credit. Refunds of unused packages must not let a user keep
the votes already spent.

## Decision
- The balance key changes from `account_id` to **`(account_id, campaign_id)`**. Ledger rows and
  reservations carry `campaign_id`. Voting looks up credit by `(actor_id, campaign_id)`.
- **Invariants:** `available >= 0` and `reserved >= 0`, enforced by conditional `UPDATE` as the reserve
  path already does, never by application code alone.
- The **reservation saga is kept** ([ADR-0006](0006-paid-vote-reservation-saga.md)): reserve at
  vote-attempt time, capture on `VoteAccepted`, release on rejection or abandonment. Only the key scope
  changes.
- Grants are created only by consuming `payment.PaymentConfirmed.v1`
  ([ADR-0011](0011-payment-and-package-purchase.md)). The public grants endpoint is removed; the existing
  idempotency by payment reference stays, with reference `payment:<order_id>`. An event that cannot be
  applied (zero credits, an order id already granted with other credit) goes to the dead-letter topic.
- **Refunds:** only unspent credit is refundable. Refund amount = min(credits granted by that order,
  current available balance for the account and campaign). Spent credit is non-refundable. A new
  `REFUND` ledger entry type is idempotent by order id through the existing unique
  `(entry_type, reference)` (reference `refund:<order_id>`): an order has one refund decision, taken
  under a row lock on the balance, so concurrent and repeated requests return the same amount. A refund
  of `0` is recorded when everything was spent. The refund request carries only the order id; the grant
  entry supplies account, campaign and credits.
- Free-vote and paid-vote quota remain separate budgets ([ADR-0004](0004-quota-counters.md)).
- Code touch points: balance key in the domain value objects (`AccountId`, `Reservation`,
  `LedgerEntry`), conditional SQL in `infrastructure/persistence/Jdbc*Repository`, and
  `V1__credit.sql` (a new migration, not an edit of V1).

## Alternatives considered
- Shared wallet per account: simpler, but mixes event revenues and complicates refunds.
- Allow negative balances for chargebacks: breaks the invariant; the debt lives in payment-service
  instead.
- Refund spent credit with a clawback of votes: conflicts with append-only vote ledgers; accepted votes
  stand.

## Consequences
- A migration for the new keys, and a decision on how to backfill existing rows (existing balances have
  no campaign).
- More balance rows; contention stays per `(account, campaign)`.
- Tests: concurrent reservations never overdraw a balance; a refund never exceeds the available balance;
  spends in campaign A never affect campaign B.

## Decisions on the questions the scope change left open (2026-11-24)
1. **Attribution of a spend to a grant: FIFO per `(account, campaign)`.** The refund formula,
   `min(credits granted by the order, current available balance)`, does not depend on it, so no code attributes
   spends to grants; FIFO is the rule to apply if refunds ever need to be split by order, for example for
   accounting. Spent credit is never refundable either way.
2. **Backfill of pre-existing balances: not done; the migration refuses.** Existing rows have no campaign and
   the ledger is append-only, so they cannot be attributed afterwards. Migration `V2` refuses to run when a
   credit table has rows, and the credit schema must be cleared explicitly first. This is safe for development
   data; a deployment with real balances needs a decision before upgrading.
