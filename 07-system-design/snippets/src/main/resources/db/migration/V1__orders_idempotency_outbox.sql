-- order-service schema (PostgreSQL / Aurora PostgreSQL). Aurora specifics: ../05-aurora-sql/.
-- Design rule: every table that receives a retried write has a natural unique key that makes the retry a no-op.

CREATE TABLE orders (
    order_id         UUID PRIMARY KEY,
    account_id       UUID         NOT NULL,
    isin             CHAR(12)     NOT NULL,
    side             VARCHAR(4)   NOT NULL CHECK (side IN ('BUY', 'SELL')),
    order_type       VARCHAR(6)   NOT NULL CHECK (order_type IN ('MARKET', 'LIMIT')),
    time_in_force    VARCHAR(3)   NOT NULL DEFAULT 'DAY',
    quantity         NUMERIC(20, 8) NOT NULL CHECK (quantity > 0),     -- fractional shares
    limit_price      NUMERIC(20, 8),
    price_currency   CHAR(3)      NOT NULL,                             -- ISO 4217 of the instrument
    status           VARCHAR(16)  NOT NULL,
    filled_quantity  NUMERIC(20, 8) NOT NULL DEFAULT 0,
    avg_fill_price   NUMERIC(20, 8),
    reject_reason    TEXT,
    version          BIGINT       NOT NULL DEFAULT 0,                   -- optimistic locking
    created_at       TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL,
    CHECK (filled_quantity <= quantity),                                -- last line of defence against overfills
    CHECK ((order_type = 'LIMIT') = (limit_price IS NOT NULL))
);

-- "My open orders" screen and the end-of-day expiry job.
CREATE INDEX idx_orders_account_created ON orders (account_id, created_at DESC);
CREATE INDEX idx_orders_open ON orders (status) WHERE status IN ('NEW', 'VALIDATED', 'ROUTED', 'PARTIALLY_FILLED');

-- Idempotency keys are scoped per account: two clients may legitimately generate the same key.
CREATE TABLE idempotency_keys (
    account_id       UUID         NOT NULL,
    idempotency_key  VARCHAR(64)  NOT NULL,
    request_hash     CHAR(64)     NOT NULL,   -- SHA-256 of the canonical request; detects key reuse with a different body
    order_id         UUID         NOT NULL REFERENCES orders (order_id) DEFERRABLE INITIALLY DEFERRED,
    created_at       TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (account_id, idempotency_key)
);
-- Retention: keep keys longer than the longest client retry window (e.g. 24-72h), purge with a batch job.
CREATE INDEX idx_idempotency_created ON idempotency_keys (created_at);

-- Fills are deduplicated by the venue execution id: a re-sent execution report hits the PK and is ignored.
CREATE TABLE order_fills (
    order_id         UUID         NOT NULL REFERENCES orders (order_id),
    fill_id          VARCHAR(64)  NOT NULL,
    quantity         NUMERIC(20, 8) NOT NULL,
    price            NUMERIC(20, 8) NOT NULL,
    executed_at      TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (order_id, fill_id)
);

-- Transactional outbox: written in the same transaction as the state change, relayed to Kafka
-- by CDC (Debezium) or a poller. Mechanics in ../03-kafka-event-driven/.
CREATE TABLE outbox (
    event_id         UUID PRIMARY KEY,
    aggregate_type   VARCHAR(32)  NOT NULL,
    aggregate_id     VARCHAR(64)  NOT NULL,   -- becomes the Kafka key -> per-order ordering
    event_type       VARCHAR(64)  NOT NULL,
    payload          JSONB        NOT NULL,   -- the full EventEnvelope
    created_at       TIMESTAMPTZ  NOT NULL,
    published_at     TIMESTAMPTZ               -- only used by the polling relay; CDC does not need it
);
CREATE INDEX idx_outbox_unpublished ON outbox (created_at) WHERE published_at IS NULL;

-- Inbox for consumers in this service: makes at-least-once delivery an exactly-once *effect*.
CREATE TABLE processed_events (
    consumer         VARCHAR(64)  NOT NULL,
    event_id         UUID         NOT NULL,
    processed_at     TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (consumer, event_id)
);

-- Local CQRS read model of buying power, fed by portfolio-service events (positions.v1).
-- Used only for a fast, *advisory* pre-check; the authoritative reservation happens in portfolio-service.
CREATE TABLE buying_power_view (
    account_id       UUID         NOT NULL,
    currency         CHAR(3)      NOT NULL,
    available        NUMERIC(20, 4) NOT NULL,
    source_version   BIGINT       NOT NULL,   -- last applied portfolio event version; ignore older events
    PRIMARY KEY (account_id, currency)
);
