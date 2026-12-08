CREATE TABLE cash_balances (
    account_id VARCHAR(64)    NOT NULL,
    currency   CHAR(3)        NOT NULL,
    balance    NUMERIC(19, 4) NOT NULL,
    reserved   NUMERIC(19, 4) NOT NULL DEFAULT 0,
    PRIMARY KEY (account_id, currency),
    -- last line of defence: even a buggy code path cannot reserve more than the balance
    CONSTRAINT reserved_within_balance CHECK (reserved >= 0 AND reserved <= balance)
);

CREATE TABLE cash_reservations (
    order_id   VARCHAR(64)    PRIMARY KEY,          -- idempotency: one reservation per order
    account_id VARCHAR(64)    NOT NULL,
    currency   CHAR(3)        NOT NULL,
    amount     NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    created_at TIMESTAMPTZ    NOT NULL DEFAULT now()
);
