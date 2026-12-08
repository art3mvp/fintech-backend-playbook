-- order-service: persistent saga state (one row per order).
CREATE TABLE place_order_saga (
    order_id        UUID         PRIMARY KEY REFERENCES orders (order_id),
    account_id      UUID         NOT NULL,
    step            VARCHAR(20)  NOT NULL,
    correlation_id  UUID         NOT NULL,
    step_deadline   TIMESTAMPTZ,                  -- NULL = no timeout for the current step
    failure_reason  VARCHAR(255),
    version         BIGINT       NOT NULL DEFAULT 0
);

-- The timeout scheduler only scans active sagas with a deadline in the past.
CREATE INDEX ix_saga_deadline ON place_order_saga (step_deadline)
    WHERE step IN ('RESERVING_CASH', 'EXECUTING', 'SETTLING', 'COMPENSATING');

-- Operational view: anything stuck or needing a human. Feed this to a dashboard/alert.
CREATE VIEW saga_needs_attention AS
SELECT order_id, account_id, step, failure_reason, step_deadline
  FROM place_order_saga
 WHERE step = 'NEEDS_ATTENTION'
    OR (step_deadline IS NOT NULL AND step_deadline < now() - interval '5 minutes');
