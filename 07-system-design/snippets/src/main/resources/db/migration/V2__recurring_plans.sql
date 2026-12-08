-- recurring-investment schema (owned by a `savings-plan` module; see designs/04-recurring-investments.md).
-- The whole design rests on one unique constraint: (plan_id, scheduled_for) in plan_runs.

CREATE TABLE recurring_plans (
    plan_id          UUID PRIMARY KEY,
    account_id       UUID          NOT NULL,
    isin             CHAR(12)      NOT NULL,
    amount           NUMERIC(20, 4) NOT NULL CHECK (amount > 0),   -- invest a fixed AMOUNT, not a quantity
    currency         CHAR(3)       NOT NULL,                        -- ISO 4217 of the amount (account currency)
    frequency        VARCHAR(8)    NOT NULL CHECK (frequency IN ('WEEKLY', 'BIWEEKLY', 'MONTHLY')),
    anchor_day       SMALLINT      NOT NULL,                        -- 1-7 (ISO day-of-week) or 1-31 (day-of-month)
    time_zone        VARCHAR(64)   NOT NULL,                        -- IANA zone of the customer, e.g. Europe/Madrid
    next_run_date    DATE          NOT NULL,                        -- LOCAL calendar date in time_zone
    next_run_at      TIMESTAMPTZ   NOT NULL,                        -- derived instant the scheduler polls on
    status           VARCHAR(12)   NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'CANCELLED')),
    consecutive_failures SMALLINT  NOT NULL DEFAULT 0,
    version          BIGINT        NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ   NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL
);

-- The scheduler's only query path: "active plans due now". Partial index keeps it small.
CREATE INDEX idx_plans_due ON recurring_plans (next_run_at) WHERE status = 'ACTIVE';

CREATE TABLE plan_runs (
    run_id           UUID PRIMARY KEY,           -- reused as the Idempotency-Key towards payments and order-service
    plan_id          UUID          NOT NULL REFERENCES recurring_plans (plan_id),
    scheduled_for    DATE          NOT NULL,     -- the plan's local date, BEFORE holiday adjustment
    trade_date       DATE          NOT NULL,     -- first trading day >= scheduled_for on the instrument's venue
    amount           NUMERIC(20, 4) NOT NULL,    -- snapshot: later plan edits must not change a run in flight
    currency         CHAR(3)       NOT NULL,
    status           VARCHAR(20)   NOT NULL,     -- SCHEDULED, FUNDING, FUNDED, ORDER_PLACED, COMPLETED, FAILED_FUNDING, FAILED, SKIPPED
    attempts         SMALLINT      NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ,
    order_id         UUID,
    failure_reason   TEXT,
    created_at       TIMESTAMPTZ   NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL,
    UNIQUE (plan_id, scheduled_for)              -- exactly-once SCHEDULING: one run per plan per period, ever
);

CREATE INDEX idx_runs_retry ON plan_runs (next_attempt_at) WHERE status IN ('SCHEDULED', 'FUNDING', 'FUNDED');

-- Claim query used by every scheduler instance concurrently.
-- SKIP LOCKED: instances never wait on each other and never claim the same plan twice in parallel.
-- (Shown here for reference; the Java side is RecurringRunMaterializer.)
--
-- SELECT plan_id, account_id, isin, amount, currency, frequency, anchor_day, time_zone, next_run_date
-- FROM recurring_plans
-- WHERE status = 'ACTIVE' AND next_run_at <= now()
-- ORDER BY next_run_at
-- LIMIT 500
-- FOR UPDATE SKIP LOCKED;
