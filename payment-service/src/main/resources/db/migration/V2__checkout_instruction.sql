-- The checkout the buyer is sent to, as the provider asked for it (ADR-0011). Stored so an order can be
-- read again later: a provider that signs a form needs the same fields on every read.
ALTER TABLE payment_order ADD COLUMN checkout_method text;
ALTER TABLE payment_order ADD COLUMN checkout_fields jsonb NOT NULL DEFAULT '{}';

-- Orders created before this migration came from the fake provider, which navigates with GET.
UPDATE payment_order SET checkout_method = 'GET' WHERE checkout_url IS NOT NULL;
