-- The provider that charges an order, and the way it does. Webhooks, reconciliation and refunds go to this provider,
-- whatever a campaign allows later. Orders that exist before this migration came from the fake provider (hosted checkout).
ALTER TABLE payment_order ADD COLUMN provider text NOT NULL DEFAULT 'fake';
ALTER TABLE payment_order ADD COLUMN method   text NOT NULL DEFAULT 'hosted_checkout';
ALTER TABLE payment_order ALTER COLUMN provider DROP DEFAULT;
ALTER TABLE payment_order ALTER COLUMN method   DROP DEFAULT;
