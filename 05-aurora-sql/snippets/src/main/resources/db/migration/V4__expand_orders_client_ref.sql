-- =============================================================================
-- V4 (EXPAND): rename orders.client_order_id -> orders.client_ref with zero downtime.
--
-- A plain RENAME COLUMN breaks every running instance of the previous release the
-- moment it commits. Expand/contract spreads the change over several releases:
--
--   release N   (this migration) add new column + sync trigger; old code still works
--   release N+1 app reads/writes client_ref only
--   backfill    copy old rows in small batches (job, not Flyway; see below)
--   release N+2 (V5, CONTRACT) enforce constraints on client_ref, drop client_order_id
--
-- Each step is backward compatible with the app version running next to it, so a
-- rolling deploy (old and new pods at the same time) and a rollback are both safe.
-- =============================================================================
SET lock_timeout = '3s';

ALTER TABLE orders ADD COLUMN client_ref TEXT;   -- nullable: old code does not write it

-- Keep both columns in sync while old and new app versions coexist.
CREATE FUNCTION orders_sync_client_ref() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.client_ref IS NULL THEN
        NEW.client_ref := NEW.client_order_id;          -- written by release N
    ELSIF NEW.client_order_id IS NULL OR NEW.client_order_id <> NEW.client_ref THEN
        NEW.client_order_id := NEW.client_ref;          -- written by release N+1
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER trg_orders_sync_client_ref
    BEFORE INSERT OR UPDATE ON orders
    FOR EACH ROW EXECUTE FUNCTION orders_sync_client_ref();

-- NOT VALID: enforced for new/updated rows immediately, existing rows are not scanned
-- now (no long lock). V5 validates it after the backfill.
ALTER TABLE orders
    ADD CONSTRAINT ck_orders_client_ref_not_null CHECK (client_ref IS NOT NULL) NOT VALID;

-- Backfill (run by an ops job between V4 and V5, NOT here, in small committed batches
-- so no transaction holds row locks for long and replicas do not fall behind):
--
--   UPDATE orders SET client_ref = client_order_id
--   WHERE order_id IN (SELECT order_id FROM orders
--                      WHERE client_ref IS NULL LIMIT 5000
--                      FOR UPDATE SKIP LOCKED);
--   -- repeat until 0 rows, sleeping between batches
