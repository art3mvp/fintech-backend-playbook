-- portfolio-service: breaks found by LedgerPositionReconciliationJob.
CREATE TABLE recon_breaks (
    id             BIGSERIAL     PRIMARY KEY,
    account_id     UUID          NOT NULL,
    isin           CHAR(12)      NOT NULL,
    ledger_qty     NUMERIC(28,8) NOT NULL,
    position_qty   NUMERIC(28,8) NOT NULL,
    first_seen_at  TIMESTAMPTZ   NOT NULL,
    last_seen_at   TIMESTAMPTZ   NOT NULL,
    runs           INT           NOT NULL,
    resolved_at    TIMESTAMPTZ,
    resolved_by    VARCHAR(100),
    resolution     TEXT
);
-- At most one OPEN break per position; resolved history is kept. Used by ON CONFLICT ... WHERE resolved_at IS NULL.
CREATE UNIQUE INDEX ux_recon_breaks_open ON recon_breaks (account_id, isin) WHERE resolved_at IS NULL;

-- order-service: transactional outbox. Written in the same transaction as the order row;
-- a relay (polling publisher or Debezium CDC) publishes it to orders.v1 and marks it sent.
CREATE TABLE outbox_events (
    id             UUID          PRIMARY KEY,         -- also used as the Kafka message id for consumer dedup
    aggregate_type VARCHAR(50)   NOT NULL,            -- 'Order'
    aggregate_id   UUID          NOT NULL,            -- orderId: used as the Kafka key, preserving per-order ordering
    event_type     VARCHAR(100)  NOT NULL,            -- 'OrderPlaced', 'OrderCancelled'
    payload        JSONB         NOT NULL,
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ
);
CREATE INDEX ix_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;
