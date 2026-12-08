CREATE TABLE orders (
    order_id        VARCHAR(64)    PRIMARY KEY,
    account_id      VARCHAR(64)    NOT NULL,
    isin            CHAR(12)       NOT NULL,
    side            VARCHAR(4)     NOT NULL CHECK (side IN ('BUY', 'SELL')),
    order_type      VARCHAR(6)     NOT NULL CHECK (order_type IN ('MARKET', 'LIMIT')),
    quantity        NUMERIC(19, 6) NOT NULL CHECK (quantity > 0),
    filled_quantity NUMERIC(19, 6) NOT NULL DEFAULT 0,
    limit_price     NUMERIC(19, 4),
    currency        CHAR(3),
    status          VARCHAR(16)    NOT NULL,
    created_at      TIMESTAMPTZ    NOT NULL,
    version         BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT filled_not_above_quantity CHECK (filled_quantity <= quantity)
);

CREATE INDEX idx_orders_account_status ON orders (account_id, status);
