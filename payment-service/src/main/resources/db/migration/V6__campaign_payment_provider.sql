-- Per-campaign switch of a payment provider. Only overrides are stored: a provider without a row here follows what the
-- deployment enables (votee.payment.enabled-providers), and deleting a row returns a campaign to that default.
-- The switch only decides which provider a NEW order may use; orders already created keep their provider.
CREATE TABLE campaign_payment_provider (
    campaign_id uuid        NOT NULL,
    provider    text        NOT NULL,
    enabled     boolean     NOT NULL,
    updated_by  text        NOT NULL,
    updated_at  timestamptz NOT NULL,
    PRIMARY KEY (campaign_id, provider)
);
