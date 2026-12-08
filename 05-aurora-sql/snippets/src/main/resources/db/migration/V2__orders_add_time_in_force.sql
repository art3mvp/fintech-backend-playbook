-- =============================================================================
-- V2: add a column safely on a hot table.
--
-- Since PostgreSQL 11, ADD COLUMN ... DEFAULT <constant> is a catalog-only change:
-- no table rewrite, so it is instant even on a billion-row table. It still needs an
-- ACCESS EXCLUSIVE lock for a moment, so we bound how long we WAIT for that lock:
-- if a long transaction holds a conflicting lock, we fail fast and retry the deploy,
-- instead of queueing and blocking every other query on "orders" behind us.
-- =============================================================================
SET lock_timeout = '3s';

ALTER TABLE orders
    ADD COLUMN time_in_force TEXT NOT NULL DEFAULT 'DAY'
        CONSTRAINT ck_orders_tif CHECK (time_in_force IN ('DAY', 'GTC', 'IOC'));
