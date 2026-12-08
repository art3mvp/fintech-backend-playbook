-- Idempotent consumer: one row per execution already applied (executions.v1 is at-least-once).
CREATE TABLE processed_executions (
    execution_id VARCHAR(64) PRIMARY KEY,
    order_id     VARCHAR(64) NOT NULL REFERENCES orders (order_id),
    processed_at TIMESTAMPTZ NOT NULL
);
