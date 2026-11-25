-- jsonb does not keep the order of object keys; a provider that signs the posted fields in order needs it.
-- json keeps the text as written, so the fields come back in the order they were stored.
ALTER TABLE payment_order ALTER COLUMN checkout_fields TYPE json USING checkout_fields::text::json;
ALTER TABLE payment_order ALTER COLUMN checkout_fields SET DEFAULT '{}';
