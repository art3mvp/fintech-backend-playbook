-- PostgreSQL / Aurora PostgreSQL. Flyway migration for the orders table used by the REST examples.

CREATE TABLE orders (
    order_id           UUID          PRIMARY KEY,
    account_id         VARCHAR(64)   NOT NULL,
    isin               CHAR(12)      NOT NULL,
    side               VARCHAR(4)    NOT NULL CHECK (side IN ('BUY', 'SELL')),
    order_type         VARCHAR(6)    NOT NULL CHECK (order_type IN ('MARKET', 'LIMIT')),
    quantity           NUMERIC(19,6) NOT NULL CHECK (quantity > 0),        -- fractional shares
    limit_price        NUMERIC(19,8),                                       -- NULL for MARKET
    limit_currency     CHAR(3),                                             -- ISO 4217
    status             VARCHAR(20)   NOT NULL,
    created_at         TIMESTAMPTZ   NOT NULL,                              -- always UTC on the wire
    version            BIGINT        NOT NULL DEFAULT 0,                    -- optimistic lock, exposed as ETag
    idempotency_key    VARCHAR(255),                                        -- backstop, see below

    CONSTRAINT limit_price_consistent CHECK (
        (order_type = 'LIMIT'  AND limit_price IS NOT NULL AND limit_currency IS NOT NULL) OR
        (order_type = 'MARKET' AND limit_price IS NULL     AND limit_currency IS NULL))
);

-- Keyset pagination index: matches ORDER BY created_at DESC, order_id DESC exactly, scoped by account,
-- so "the next 50 orders of account X after position P" is an index range scan, whatever the page number.
CREATE INDEX orders_account_keyset_idx ON orders (account_id, created_at DESC, order_id DESC);

-- Second line of defence for POST idempotency: even if the idempotency_keys record is lost or expired,
-- the same key can never create two orders for the same account. NULLs are allowed (internal creations).
CREATE UNIQUE INDEX orders_account_idem_key_uq ON orders (account_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
