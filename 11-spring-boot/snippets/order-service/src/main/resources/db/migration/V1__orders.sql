-- Flyway migration: the schema is versioned with the code and applied on startup (or by a
-- pre-deploy job). Hibernate runs with ddl-auto=validate and never changes the schema.

CREATE TABLE orders (
    order_id        UUID            PRIMARY KEY,
    account_id      UUID            NOT NULL,
    isin            VARCHAR(12)     NOT NULL,
    side            VARCHAR(4)      NOT NULL CHECK (side IN ('BUY', 'SELL')),
    type            VARCHAR(6)      NOT NULL CHECK (type IN ('MARKET', 'LIMIT')),
    quantity        NUMERIC(19, 6)  NOT NULL CHECK (quantity > 0),
    limit_price     NUMERIC(19, 6),
    currency        VARCHAR(3)      NOT NULL,
    status          VARCHAR(20)     NOT NULL,
    filled_quantity NUMERIC(19, 6)  NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ     NOT NULL,
    version         BIGINT          NOT NULL DEFAULT 0
);

CREATE INDEX ix_orders_account_status ON orders (account_id, status);
CREATE INDEX ix_orders_status_created ON orders (status, created_at) WHERE type = 'LIMIT';

-- Idempotent Kafka consumer: one row per execution already applied.
CREATE TABLE processed_executions (
    execution_id UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL
);

-- acme-idempotency-spring-boot-starter
CREATE TABLE idempotency_keys (
    scoped_key    CHAR(64)    PRIMARY KEY,           -- sha256(principal|method|uri|client key)
    fingerprint   CHAR(64)    NOT NULL,              -- sha256(request body)
    status        VARCHAR(12) NOT NULL,              -- IN_PROGRESS | COMPLETED
    response_json TEXT,
    created_at    TIMESTAMPTZ NOT NULL,
    expires_at    TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_idempotency_expires ON idempotency_keys (expires_at);

-- ShedLock (table layout from the ShedLock README)
CREATE TABLE shedlock (
    name       VARCHAR(64)  NOT NULL,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
);
