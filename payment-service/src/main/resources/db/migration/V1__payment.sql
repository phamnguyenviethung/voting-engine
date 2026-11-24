-- Payment context (owned by payment-service). See ADR-0011.
-- Amounts are minor currency units. An order snapshots the package price when it is created.

CREATE TABLE payment_order (
    order_id         uuid        PRIMARY KEY,
    account_id       text        NOT NULL,
    campaign_id      uuid        NOT NULL,
    package_id       uuid,
    kind             text        NOT NULL CHECK (kind IN ('PURCHASE', 'DEBT_SETTLEMENT')),
    amount           bigint      NOT NULL CHECK (amount > 0),
    currency         text        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    credits          bigint      NOT NULL CHECK (credits >= 0),
    state            text        NOT NULL CHECK (state IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED', 'DISPUTED')),
    debt_id          uuid,
    checkout_url     text,
    refunded_credits bigint      NOT NULL DEFAULT 0 CHECK (refunded_credits >= 0),
    created_at       timestamptz NOT NULL,
    updated_at       timestamptz NOT NULL,
    CHECK ((kind = 'PURCHASE' AND package_id IS NOT NULL AND credits > 0 AND debt_id IS NULL)
        OR (kind = 'DEBT_SETTLEMENT' AND debt_id IS NOT NULL AND credits = 0))
);

CREATE INDEX payment_order_pending_idx ON payment_order (created_at) WHERE state = 'PENDING';
CREATE INDEX payment_order_account_idx ON payment_order (account_id, campaign_id);
CREATE INDEX payment_order_debt_idx ON payment_order (debt_id) WHERE debt_id IS NOT NULL;

-- A chargeback debt of an (account, campaign): it blocks purchases there until settled. It is never a
-- negative credit balance. One debt per disputed order.
CREATE TABLE payment_debt (
    debt_id             uuid        PRIMARY KEY,
    account_id          text        NOT NULL,
    campaign_id         uuid        NOT NULL,
    order_id            uuid        NOT NULL UNIQUE REFERENCES payment_order (order_id),
    amount              bigint      NOT NULL CHECK (amount > 0),
    currency            text        NOT NULL,
    state               text        NOT NULL CHECK (state IN ('OPEN', 'SETTLED')),
    settled_by_order_id uuid        REFERENCES payment_order (order_id),
    created_at          timestamptz NOT NULL,
    updated_at          timestamptz NOT NULL
);

CREATE INDEX payment_debt_open_idx ON payment_debt (account_id, campaign_id) WHERE state = 'OPEN';

ALTER TABLE payment_order ADD CONSTRAINT payment_order_debt_fk FOREIGN KEY (debt_id) REFERENCES payment_debt (debt_id);

-- Every provider delivery, by the provider's event id: the primary key makes redelivery a no-op.
CREATE TABLE webhook_event (
    provider    text        NOT NULL,
    event_id    text        NOT NULL,
    order_id    uuid        NOT NULL,
    event_type  text        NOT NULL,
    occurred_at timestamptz NOT NULL,
    received_at timestamptz NOT NULL,
    PRIMARY KEY (provider, event_id)
);

CREATE TABLE outbox_event (
    id             bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id       uuid        NOT NULL UNIQUE,
    event_type     text        NOT NULL,
    schema_version integer     NOT NULL,
    aggregate_type text        NOT NULL,
    aggregate_id   text        NOT NULL,
    partition_key  text        NOT NULL,
    payload        jsonb       NOT NULL,
    occurred_at    timestamptz NOT NULL,
    published_at   timestamptz
);

CREATE INDEX outbox_event_unpublished_idx ON outbox_event (id) WHERE published_at IS NULL;
