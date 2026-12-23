-- What an unpaid order is for. At most one PENDING order exists per key, so asking twice for the same purchase (a double
-- click, a client retry) yields one payable order. Null for orders created before this migration: they are never reused.
ALTER TABLE payment_order ADD COLUMN pending_key text;
CREATE UNIQUE INDEX payment_order_pending_key_idx ON payment_order (pending_key) WHERE state = 'PENDING';

-- When reconciliation last asked the provider about the order. It takes the order it has not looked at for longest, so
-- checkouts nobody completes cannot keep it from reaching a paid order.
ALTER TABLE payment_order ADD COLUMN reconciled_at timestamptz;
DROP INDEX payment_order_pending_idx;
CREATE INDEX payment_order_reconcile_idx ON payment_order ((COALESCE(reconciled_at, created_at))) WHERE state = 'PENDING';

-- A buyer's own order list, newest first.
CREATE INDEX payment_order_history_idx ON payment_order (account_id, created_at DESC, order_id DESC);
