-- Tables used by the corrected examples (PostgreSQL / Aurora PostgreSQL).

CREATE TABLE cash_balances (
    account_id  UUID           NOT NULL,
    currency    CHAR(3)        NOT NULL,             -- ISO 4217
    available   NUMERIC(19, 4) NOT NULL CHECK (available >= 0),  -- last line of defence against overdraw
    reserved    NUMERIC(19, 4) NOT NULL CHECK (reserved >= 0),
    version     BIGINT         NOT NULL DEFAULT 0,
    PRIMARY KEY (account_id, currency)
);

CREATE TABLE cash_reservations (
    order_id    UUID           PRIMARY KEY,          -- one reservation per order: idempotency
    account_id  UUID           NOT NULL,
    amount      NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    currency    CHAR(3)        NOT NULL,
    created_at  TIMESTAMPTZ    NOT NULL
);

CREATE TABLE positions (
    account_id  UUID           NOT NULL,
    isin        CHAR(12)       NOT NULL,
    quantity    NUMERIC(19, 6) NOT NULL,
    updated_at  TIMESTAMPTZ    NOT NULL,
    PRIMARY KEY (account_id, isin)
);

-- Inbox / idempotent consumer: one row per (consumer, event) ever processed.
CREATE TABLE processed_events (
    consumer      VARCHAR(64)  NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (consumer, event_id)
);
-- Retention: purge rows older than the topic's retention + max replay window (scheduled job).
