-- PostgreSQL (Aurora PostgreSQL compatible). Owned by Flyway; Hibernate runs with ddl-auto=validate.

CREATE TABLE orders (
    id                   UUID          PRIMARY KEY,
    account_id           VARCHAR(64)   NOT NULL,
    isin                 VARCHAR(12)   NOT NULL,
    side                 VARCHAR(4)    NOT NULL CHECK (side IN ('BUY', 'SELL')),
    order_type           VARCHAR(10)   NOT NULL CHECK (order_type IN ('MARKET', 'LIMIT')),
    quantity             NUMERIC(19,6) NOT NULL CHECK (quantity > 0),
    limit_price_amount   NUMERIC(19,6),
    limit_price_currency VARCHAR(3),
    status               VARCHAR(20)   NOT NULL,
    created_at           TIMESTAMPTZ   NOT NULL,
    version              BIGINT        NOT NULL,
    -- The DB repeats the most important domain rule as a last line of defence.
    CONSTRAINT limit_price_consistent CHECK (
        (order_type = 'LIMIT'  AND limit_price_amount IS NOT NULL AND limit_price_currency IS NOT NULL) OR
        (order_type = 'MARKET' AND limit_price_amount IS NULL     AND limit_price_currency IS NULL))
);

CREATE INDEX idx_orders_account_created ON orders (account_id, created_at DESC);

-- Transactional outbox: written in the same transaction as the order row.
CREATE TABLE outbox_event (
    id             UUID         PRIMARY KEY,
    aggregate_type VARCHAR(50)  NOT NULL,
    aggregate_id   VARCHAR(64)  NOT NULL,
    event_type     VARCHAR(100) NOT NULL,
    topic          VARCHAR(100) NOT NULL,
    message_key    VARCHAR(64)  NOT NULL,
    payload        JSONB        NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    published_at   TIMESTAMPTZ
);

-- The relay polls unpublished rows in insertion order.
CREATE INDEX idx_outbox_unpublished ON outbox_event (created_at) WHERE published_at IS NULL;
