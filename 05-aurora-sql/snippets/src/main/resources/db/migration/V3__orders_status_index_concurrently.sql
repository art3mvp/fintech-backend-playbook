-- =============================================================================
-- V3: build an index without blocking writes.
--
-- Plain CREATE INDEX takes a SHARE lock: reads continue but every INSERT/UPDATE/DELETE
-- on "orders" waits until the build finishes (minutes on a big table = outage).
-- CREATE INDEX CONCURRENTLY allows writes, at the cost of two table scans and the rule
-- that it cannot run inside a transaction block -> see V3__...sql.conf
-- (executeInTransaction=false). Flyway's PostgreSQL transactional advisory lock must
-- also be off for CONCURRENTLY (spring.flyway.postgresql.transactional-lock=false).
--
-- If it fails half-way it leaves an INVALID index: check pg_index.indisvalid,
-- DROP INDEX CONCURRENTLY it and rerun. IF NOT EXISTS would silently keep an invalid one.
-- =============================================================================
CREATE INDEX CONCURRENTLY ix_orders_account_status
    ON orders (account_id, status, created_at DESC);
