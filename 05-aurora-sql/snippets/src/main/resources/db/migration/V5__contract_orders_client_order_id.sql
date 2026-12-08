-- =============================================================================
-- V5 (CONTRACT): ship ONLY when no running instance reads client_order_id any more
-- and the backfill reports zero NULLs. Non-transactional (see .conf) because of
-- CONCURRENTLY; every statement is individually short or non-blocking.
-- =============================================================================
SET lock_timeout = '3s';

-- Scans the table but takes only SHARE UPDATE EXCLUSIVE: reads and writes continue.
ALTER TABLE orders VALIDATE CONSTRAINT ck_orders_client_ref_not_null;

-- With a validated CHECK (col IS NOT NULL), PostgreSQL 12+ skips the full-table scan here.
ALTER TABLE orders ALTER COLUMN client_ref SET NOT NULL;
ALTER TABLE orders DROP CONSTRAINT ck_orders_client_ref_not_null;

-- Build the new uniqueness without blocking writes, then attach it as a constraint.
CREATE UNIQUE INDEX CONCURRENTLY uq_orders_client_ref_idx ON orders (account_id, client_ref);
ALTER TABLE orders ADD CONSTRAINT uq_orders_client_ref UNIQUE USING INDEX uq_orders_client_ref_idx;

DROP TRIGGER trg_orders_sync_client_ref ON orders;
DROP FUNCTION orders_sync_client_ref();

-- Dropping a column is catalog-only (space is reclaimed by later rewrites/vacuum).
ALTER TABLE orders DROP COLUMN client_order_id;   -- also drops uq_orders_client_order
