-- Vote packages (ADR-0011): bundles of credits sold for one campaign. Prices are minor currency units.
-- payment-service snapshots the price into each order, so editing a package never changes an order.
CREATE TABLE vote_package (
    package_id  uuid        PRIMARY KEY,
    campaign_id uuid        NOT NULL REFERENCES campaign (campaign_id),
    name        text        NOT NULL,
    price       bigint      NOT NULL CHECK (price > 0),
    currency    text        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    credits     bigint      NOT NULL CHECK (credits > 0),
    active      boolean     NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL,
    updated_at  timestamptz NOT NULL
);

CREATE INDEX vote_package_campaign_idx ON vote_package (campaign_id, created_at);
