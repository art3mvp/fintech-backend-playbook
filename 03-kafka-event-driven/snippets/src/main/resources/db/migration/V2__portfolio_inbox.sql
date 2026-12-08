-- portfolio-service schema. Separate database from order-service (database per service).

-- Inbox / dedup table. One row per (consumer, event) successfully processed.
-- The INSERT happens in the SAME transaction as the business update, so "processed" and
-- "effect applied" can never disagree. The PK makes concurrent duplicates fail fast.
CREATE TABLE processed_event (
    consumer_name  VARCHAR(100) NOT NULL,          -- e.g. 'portfolio-service.executions'
    event_id       UUID         NOT NULL,
    topic          VARCHAR(249) NOT NULL,
    kafka_partition INT         NOT NULL,
    kafka_offset   BIGINT       NOT NULL,          -- handy when debugging replays
    processed_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);

-- Dedup window: keep rows longer than the longest possible redelivery (topic retention + replay
-- window). Deleting too early turns a late duplicate into a double-booked fill.
CREATE INDEX ix_processed_event_age ON processed_event (processed_at);

CREATE TABLE position (
    account_id  UUID           NOT NULL,
    isin        CHAR(12)       NOT NULL,
    quantity    NUMERIC(20, 8) NOT NULL CHECK (quantity >= 0),   -- no short selling for retail
    cost_basis  NUMERIC(24, 8) NOT NULL,                         -- total cost of the open quantity
    currency    CHAR(3)        NOT NULL,
    updated_at  TIMESTAMPTZ    NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, isin)
);

-- Business-level idempotency as a second safety net: one ledger row per venue execution id.
CREATE TABLE position_ledger (
    execution_id  VARCHAR(64)    PRIMARY KEY,
    account_id    UUID           NOT NULL,
    isin          CHAR(12)       NOT NULL,
    signed_qty    NUMERIC(20, 8) NOT NULL,
    price         NUMERIC(20, 8) NOT NULL,
    currency      CHAR(3)        NOT NULL,
    executed_at   TIMESTAMPTZ    NOT NULL
);
