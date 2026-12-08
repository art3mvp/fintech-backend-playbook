-- portfolio-service (Aurora PostgreSQL). Flyway migration.
-- Rules applied:
--   * Money = NUMERIC amount + CHAR(3) ISO 4217 code, ALWAYS as a pair of columns. Never FLOAT/REAL/DOUBLE.
--   * NUMERIC(19,4): one scale for every currency (JPY 0, EUR 2, KWD 3 all fit). The application
--     normalises to the currency's minor units; the DB never rounds because 4 >= every cash currency we support.
--     (PostgreSQL NUMERIC rounds silently to the column scale on insert: the app must round first, explicitly.)
--   * Instants as TIMESTAMPTZ (stored as UTC); business dates (trade date, settlement date) as DATE.

CREATE TABLE cash_balance (
    account_id      UUID          NOT NULL,
    currency        CHAR(3)       NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    amount          NUMERIC(19,4) NOT NULL,
    version         BIGINT        NOT NULL DEFAULT 0,      -- optimistic locking
    updated_at      TIMESTAMPTZ   NOT NULL,
    PRIMARY KEY (account_id, currency)                      -- one row per currency wallet
);

-- Append-only: rates are never updated in place, so any past conversion can be replayed.
CREATE TABLE fx_rate_snapshot (
    snapshot_id     TEXT          NOT NULL,
    base_currency   CHAR(3)       NOT NULL,
    quote_currency  CHAR(3)       NOT NULL,
    bid             NUMERIC(28,12) NOT NULL CHECK (bid > 0),
    ask             NUMERIC(28,12) NOT NULL CHECK (ask >= bid),
    source          TEXT          NOT NULL,                 -- liquidity provider / fixing name
    as_of           TIMESTAMPTZ   NOT NULL,                 -- when the provider observed the rate
    received_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),   -- when we stored it
    PRIMARY KEY (snapshot_id, base_currency, quote_currency)
);

-- One row per executed conversion: everything needed to explain it later, without recomputing.
CREATE TABLE fx_conversion (
    conversion_id   UUID          PRIMARY KEY,
    account_id      UUID          NOT NULL,
    order_id        UUID,                                   -- the trade that required the conversion, if any
    source_amount   NUMERIC(19,4) NOT NULL,
    source_currency CHAR(3)       NOT NULL,
    target_amount   NUMERIC(19,4) NOT NULL,
    target_currency CHAR(3)       NOT NULL,
    applied_rate    NUMERIC(28,16) NOT NULL,                -- exactly the rate used, incl. markup
    mid_rate        NUMERIC(28,16) NOT NULL,
    fee_amount      NUMERIC(19,4) NOT NULL,                 -- in target currency, for costs & charges reports
    snapshot_id     TEXT          NOT NULL,
    rate_as_of      TIMESTAMPTZ   NOT NULL,
    rounding_mode   TEXT          NOT NULL,                 -- the policy in force at the time
    created_at      TIMESTAMPTZ   NOT NULL,
    CHECK (source_currency <> target_currency)
);
CREATE INDEX fx_conversion_account_created ON fx_conversion (account_id, created_at);

-- Alternative some teams prefer: BIGINT minor units (amount_minor BIGINT + currency).
-- + integer arithmetic, compact, no scale questions in the DB
-- - the meaning of the number depends on the currency (1050 = 10.50 EUR but 1050 JPY and 1.050 KWD),
--   so every ad-hoc SQL query, report and BI tool must know the minor-unit table; prices with more
--   decimals than the currency need a different column type anyway.
