-- order-service schema (PostgreSQL / Aurora PostgreSQL), Flyway migration.

CREATE TABLE orders (
    order_id      UUID PRIMARY KEY,
    account_id    UUID           NOT NULL,
    isin          CHAR(12)       NOT NULL,
    side          VARCHAR(4)     NOT NULL CHECK (side IN ('BUY', 'SELL')),
    order_type    VARCHAR(6)     NOT NULL CHECK (order_type IN ('MARKET', 'LIMIT')),
    quantity      NUMERIC(20, 8) NOT NULL CHECK (quantity > 0),
    limit_price   NUMERIC(20, 8),
    currency      CHAR(3)        NOT NULL,
    status        VARCHAR(20)    NOT NULL,
    version       BIGINT         NOT NULL DEFAULT 0,   -- optimistic locking + event ordering
    created_at    TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- Transactional outbox: written in the SAME local transaction as the business change.
-- A relay (polling) or Debezium (CDC) ships rows to Kafka afterwards: at-least-once.
CREATE TABLE outbox_event (
    seq               BIGSERIAL    PRIMARY KEY,          -- relay reads in this order
    event_id          UUID         NOT NULL UNIQUE,      -- = envelope.eventId, consumer dedup key
    aggregate_type    VARCHAR(64)  NOT NULL,             -- 'Order'  (Debezium router: topic routing)
    aggregate_id      VARCHAR(64)  NOT NULL,             -- orderId
    aggregate_version BIGINT       NOT NULL,             -- lets consumers drop stale/out-of-order events
    topic             VARCHAR(249) NOT NULL,
    message_key       VARCHAR(255) NOT NULL,             -- accountId -> partition
    event_type        VARCHAR(128) NOT NULL,
    payload           JSONB        NOT NULL,             -- full envelope, already serialised
    headers           JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at      TIMESTAMPTZ,
    attempts          INT          NOT NULL DEFAULT 0
);

-- Partial index: the relay only ever scans unpublished rows, so the index stays tiny.
CREATE INDEX ix_outbox_unpublished ON outbox_event (seq) WHERE published_at IS NULL;

-- Relay query (see OutboxRelay). Run inside a transaction that first takes an advisory lock,
-- so only ONE relay instance publishes at a time (parallel relays would reorder same-key events).
--
--   SELECT pg_try_advisory_xact_lock(hashtext('order-service-outbox-relay'));
--   SELECT seq, event_id, topic, message_key, payload, headers
--     FROM outbox_event
--    WHERE published_at IS NULL
--    ORDER BY seq
--    LIMIT 200
--      FOR UPDATE SKIP LOCKED;
--   UPDATE outbox_event SET published_at = now() WHERE seq = ANY(:sentSeqs);

-- Housekeeping: published rows are only kept for troubleshooting. At high volume prefer
-- time-based table partitioning and DROP PARTITION over a big DELETE (no bloat, no vacuum storm).
--   DELETE FROM outbox_event WHERE published_at < now() - interval '7 days';
