-- =============================================================================
-- Acme Invest - SQL cookbook (PostgreSQL 16 / Aurora PostgreSQL).
-- Every query runs against V1..V5 + seed-demo-data.sql. Parameters are written as
-- :name (bind them from JdbcClient / jOOQ / JPA; never concatenate strings).
-- =============================================================================


-- -----------------------------------------------------------------------------
-- 1. Running position per instrument after each fill (window function).
--    SUM() OVER (PARTITION BY ... ORDER BY ...) = cumulative sum within each instrument.
--    ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW is explicit on purpose: the default
--    frame with ORDER BY is RANGE, which lumps together rows with the same executed_at.
-- -----------------------------------------------------------------------------
SELECT t.instrument_id,
       t.executed_at,
       t.side,
       t.quantity,
       SUM(CASE t.side WHEN 'BUY' THEN t.quantity ELSE -t.quantity END)
           OVER (PARTITION BY t.instrument_id
                 ORDER BY t.executed_at, t.trade_id
                 ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS running_position
FROM trades t
WHERE t.account_id = :accountId
  AND t.executed_at >= :from            -- partition pruning: only the months in range
ORDER BY t.instrument_id, t.executed_at, t.trade_id;


-- -----------------------------------------------------------------------------
-- 2. Latest price per instrument - three ways, know when each wins.
-- -----------------------------------------------------------------------------

-- 2a. ROW_NUMBER(): portable SQL, but ranks EVERY row then filters (reads the whole table).
SELECT instrument_id, as_of, price
FROM (SELECT p.*,
             ROW_NUMBER() OVER (PARTITION BY instrument_id ORDER BY as_of DESC) AS rn
      FROM instrument_prices p) ranked
WHERE rn = 1;

-- 2b. DISTINCT ON: PostgreSQL-specific, concise; still one pass over the table/index.
SELECT DISTINCT ON (instrument_id) instrument_id, as_of, price
FROM instrument_prices
ORDER BY instrument_id, as_of DESC;

-- 2c. LATERAL + LIMIT 1: one index probe per instrument on PK (instrument_id, as_of).
--     Best when there are few instruments and many prices each (it is O(instruments)).
SELECT i.instrument_id, i.isin, lp.as_of, lp.price
FROM instruments i
CROSS JOIN LATERAL (
    SELECT p.as_of, p.price
    FROM instrument_prices p
    WHERE p.instrument_id = i.instrument_id
    ORDER BY p.as_of DESC
    LIMIT 1) lp;


-- -----------------------------------------------------------------------------
-- 3. Day-over-day price change with LAG() (previous row in the same partition).
-- -----------------------------------------------------------------------------
SELECT instrument_id, as_of, price,
       price - LAG(price) OVER w                                  AS abs_change,
       round((price / LAG(price) OVER w - 1) * 100, 4)            AS pct_change
FROM instrument_prices
WHERE instrument_id = :instrumentId
WINDOW w AS (PARTITION BY instrument_id ORDER BY as_of)
ORDER BY as_of DESC
LIMIT 30;


-- -----------------------------------------------------------------------------
-- 4. Unrealised P&L per account in its holdings currency (aggregate + CTEs).
--    CTEs are inlined by the planner since PG12 unless MATERIALIZED is written, so they
--    are a readability tool, not an optimisation fence (the opposite of old advice).
-- -----------------------------------------------------------------------------
WITH latest_price AS (
    SELECT DISTINCT ON (instrument_id) instrument_id, price, currency
    FROM instrument_prices
    ORDER BY instrument_id, as_of DESC
),
valued AS (
    SELECT pos.account_id,
           pos.instrument_id,
           pos.quantity,
           pos.quantity * pos.avg_cost AS cost_basis,
           pos.quantity * lp.price     AS market_value,
           lp.currency
    FROM positions pos
    JOIN latest_price lp USING (instrument_id)
    WHERE pos.quantity > 0
)
SELECT account_id,
       currency,
       COUNT(*)                                                    AS holdings,
       round(SUM(cost_basis), 2)                                   AS cost_basis,
       round(SUM(market_value), 2)                                 AS market_value,
       round(SUM(market_value - cost_basis), 2)                    AS unrealised_pnl,
       round(100 * SUM(market_value - cost_basis)
                 / NULLIF(SUM(cost_basis), 0), 2)                  AS unrealised_pnl_pct
FROM valued
GROUP BY account_id, currency              -- never SUM across currencies without FX
ORDER BY unrealised_pnl DESC
LIMIT 20;


-- -----------------------------------------------------------------------------
-- 5. Upsert a position when a BUY fill arrives (INSERT ... ON CONFLICT).
--    Atomic in one statement: no "SELECT then INSERT or UPDATE" race between two
--    consumers. EXCLUDED is the row we tried to insert. Weighted average cost:
--    (q_old * c_old + q_fill * p_fill) / (q_old + q_fill)
-- -----------------------------------------------------------------------------
INSERT INTO positions AS p (account_id, instrument_id, quantity, avg_cost, cost_currency)
VALUES (:accountId, :instrumentId, :fillQty, :fillPrice, :currency)
ON CONFLICT (account_id, instrument_id) DO UPDATE
SET avg_cost   = round((p.quantity * p.avg_cost + EXCLUDED.quantity * EXCLUDED.avg_cost)
                       / (p.quantity + EXCLUDED.quantity), 6),
    quantity   = p.quantity + EXCLUDED.quantity,
    version    = p.version + 1,
    updated_at = now()
RETURNING quantity, avg_cost, version;
-- Not idempotent on its own: a redelivered Kafka fill would be applied twice. Pair it
-- with the trades UNIQUE(exec_id, executed_at) insert in the same transaction, and skip
-- the upsert when that insert hits the conflict (see 8).


-- -----------------------------------------------------------------------------
-- 6. Keyset (seek) pagination vs OFFSET for "my orders, newest first".
--    Index: ix_orders_account_created (account_id, created_at DESC, order_id DESC)
-- -----------------------------------------------------------------------------

-- OFFSET: the database still produces and throws away the first :offset rows, so page
-- 5,000 costs 5,000 pages of work, and concurrent inserts shift rows between pages.
SELECT order_id, created_at, status
FROM orders
WHERE account_id = :accountId
ORDER BY created_at DESC, order_id DESC
LIMIT 50 OFFSET :offset;

-- Keyset: "give me 50 rows strictly after the last one I saw". Constant cost per page,
-- stable under inserts. order_id is the tie-breaker so the order is total.
-- The row-value comparison maps directly onto the composite index range.
SELECT order_id, created_at, status
FROM orders
WHERE account_id = :accountId
  AND (created_at, order_id) < (:lastCreatedAt, :lastOrderId)
ORDER BY created_at DESC, order_id DESC
LIMIT 50;


-- -----------------------------------------------------------------------------
-- 7. Data-modifying CTE: expire stale open DAY orders, release their reserved cash
--    and emit events - one statement, one transaction, one round trip.
-- -----------------------------------------------------------------------------
WITH expired AS (
    UPDATE orders o
    SET status = 'CANCELLED', updated_at = now(), version = o.version + 1
    WHERE o.status IN ('NEW', 'VALIDATED')
      AND o.time_in_force = 'DAY'
      AND o.created_at < :marketCloseUtc
    RETURNING o.order_id, o.account_id, o.currency, o.reserved_amount
),
released AS (
    UPDATE cash_balances cb
    SET available  = cb.available + x.total,
        reserved   = cb.reserved  - x.total,
        version    = cb.version + 1,
        updated_at = now()
    FROM (SELECT account_id, currency, SUM(reserved_amount) AS total
          FROM expired GROUP BY account_id, currency) x
    WHERE cb.account_id = x.account_id AND cb.currency = x.currency
    RETURNING cb.account_id
)
INSERT INTO outbox (aggregate_type, aggregate_id, event_type, topic, payload)
SELECT 'Order', e.order_id::text, 'OrderCancelled', 'orders.v1',
       jsonb_build_object('orderId', e.order_id, 'accountId', e.account_id,
                          'reason', 'DAY_ORDER_EXPIRED')
FROM expired e;
-- (A real job would also write RELEASE journals to the ledger; omitted for brevity.)


-- -----------------------------------------------------------------------------
-- 8. Idempotent fill ingestion: insert the trade, learn whether it is new.
--    ON CONFLICT DO NOTHING + RETURNING returns zero rows for a duplicate exec_id,
--    so the caller skips the position/ledger updates for redelivered messages.
-- -----------------------------------------------------------------------------
INSERT INTO trades (trade_id, order_id, account_id, instrument_id, side, quantity,
                    price, currency, exec_id, executed_at)
VALUES (:tradeId, :orderId, :accountId, :instrumentId, :side, :qty, :price, :currency,
        :execId, :executedAt)
ON CONFLICT (exec_id, executed_at) DO NOTHING
RETURNING trade_id;


-- -----------------------------------------------------------------------------
-- 9. Idempotency-Key claim for POST /orders.
--    First request inserts IN_PROGRESS and proceeds; a concurrent duplicate gets
--    zero rows and must read the existing row (409 if IN_PROGRESS, replay the stored
--    response if COMPLETED, 422 if request_hash differs = same key, different body).
-- -----------------------------------------------------------------------------
INSERT INTO idempotency_keys (account_id, idempotency_key, request_hash, status, expires_at)
VALUES (:accountId, :key, :requestHash, 'IN_PROGRESS', now() + interval '24 hours')
ON CONFLICT (account_id, idempotency_key) DO NOTHING
RETURNING idempotency_key;


-- -----------------------------------------------------------------------------
-- 10. Ledger reconciliation: the projection must equal the ledger, to the cent.
--     Any row returned is an incident (alert, do not auto-fix).
-- -----------------------------------------------------------------------------
WITH ledger AS (
    SELECT la.account_id, la.currency,
           SUM(p.amount) FILTER (WHERE la.kind = 'CUSTOMER_CASH_AVAILABLE') AS available,
           SUM(p.amount) FILTER (WHERE la.kind = 'CUSTOMER_CASH_RESERVED')  AS reserved
    FROM postings p
    JOIN ledger_accounts la USING (ledger_account_id)
    WHERE la.account_id IS NOT NULL
    GROUP BY la.account_id, la.currency
)
SELECT cb.account_id, cb.currency,
       cb.available AS projected_available, COALESCE(-l.available, 0) AS ledger_available,
       cb.reserved  AS projected_reserved,  COALESCE(-l.reserved, 0)  AS ledger_reserved
FROM cash_balances cb
LEFT JOIN ledger l USING (account_id, currency)
-- Customer balances are liabilities for the broker: credits (negative) increase them.
WHERE cb.available <> COALESCE(-l.available, 0)
   OR cb.reserved  <> COALESCE(-l.reserved, 0);
