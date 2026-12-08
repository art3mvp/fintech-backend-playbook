-- =============================================================================
-- EXPLAIN before/after an index, on the seed data (1M orders, 200 instruments).
-- Plans below were captured on PostgreSQL 16 on a laptop-class VM; absolute times will
-- differ on Aurora, but the SHAPE of the plan and the BUFFERS counts are what you read.
--
-- Use case: execution-service ops screen "orders for one instrument in the last 30 days,
-- newest first" (and the count for the header).
-- =============================================================================

-- Always ANALYZE + BUFFERS. ANALYZE executes the query (wrap DML in BEGIN ... ROLLBACK).
EXPLAIN (ANALYZE, BUFFERS)
SELECT order_id, account_id, side, quantity, limit_price, status, created_at
FROM orders
WHERE instrument_id = :instrumentId
  AND created_at >= now() - interval '30 days'
ORDER BY created_at DESC
LIMIT 50;

-- ---------------------------------------------------------------------------
-- BEFORE: no index starting with instrument_id
-- ---------------------------------------------------------------------------
-- Limit  (actual time=48.474..51.007 rows=50 loops=1)
--   Buffers: shared hit=7883 read=12600                 <-- ~20k pages (8 KB each) touched
--   ->  Gather Merge
--         Workers Planned: 2   Workers Launched: 2
--         ->  Sort  Sort Key: created_at DESC
--               Sort Method: top-N heapsort  Memory: 36kB
--               ->  Parallel Seq Scan on orders  (actual rows=137 loops=3)
--                     Filter: ((instrument_id = '...') AND (created_at >= (now() - '30 days')))
--                     Rows Removed by Filter: 333197   <-- per worker: ~1M rows read to keep 410
-- Execution Time: 51.036 ms
--
-- How to read it:
--  * "Seq Scan" + huge "Rows Removed by Filter" = the predicate is not served by an index.
--  * "read=12600" = pages pulled from storage, not cache. On Aurora that is network I/O to
--    the storage layer (and, on Aurora Standard, billed I/O).
--  * The Sort node exists only because no index provides created_at order.
--  * 51 ms looks harmless in isolation; at 200 requests/s it is 10 CPU-seconds per second.

-- ---------------------------------------------------------------------------
-- WRONG column order: range column first
-- ---------------------------------------------------------------------------
CREATE INDEX ix_wrong ON orders (created_at DESC, instrument_id);

EXPLAIN (ANALYZE, BUFFERS)
SELECT count(*) FROM orders
WHERE instrument_id = :instrumentId AND created_at >= now() - interval '30 days';
-- Aggregate  (actual time=2.062 rows=1)
--   Buffers: shared hit=1 read=407
--   ->  Index Only Scan using ix_wrong on orders  (actual rows=410)
--         Index Cond: ((created_at >= ...) AND (instrument_id = '...'))
--
-- It "uses an index", but walks EVERY entry of the last 30 days (all instruments) and
-- checks instrument_id on each: 408 pages for 410 rows. The equality column after a range
-- column cannot narrow the scan. With LIMIT 50 this hides well in tests and degrades as
-- volume grows - the classic "fine in staging, slow in prod".
DROP INDEX ix_wrong;

-- ---------------------------------------------------------------------------
-- AFTER: equality column first, then the range/sort column
-- (in production: CREATE INDEX CONCURRENTLY, see V3 migration)
-- ---------------------------------------------------------------------------
CREATE INDEX ix_orders_instrument_created ON orders (instrument_id, created_at DESC);

-- Same SELECT ... LIMIT 50 as above:
-- Limit  (actual time=0.039..0.100 rows=50 loops=1)
--   Buffers: shared hit=50 read=3
--   ->  Index Scan using ix_orders_instrument_created on orders  (actual rows=50)
--         Index Cond: ((instrument_id = '...') AND (created_at >= (now() - '30 days')))
-- Execution Time: 0.113 ms                     <-- ~450x faster, ~400x fewer pages
--
--  * No Sort node: the index already yields rows in created_at DESC order, and the Limit
--    stops the scan after 50 rows (that is why LIMIT + matching ORDER BY is so cheap).
--  * ~50 buffers = roughly one heap page per row fetched (rows are scattered in the heap).

-- Same count(*) as above:
-- Aggregate  (actual time=0.065 rows=1)
--   Buffers: shared hit=4 read=2
--   ->  Index Only Scan using ix_orders_instrument_created on orders  (actual rows=410)
--         Heap Fetches: 0                     <-- answered from the index alone
--
-- "Index Only Scan" needs (a) every referenced column in the index and (b) heap pages
-- marked all-visible in the visibility map (kept up by VACUUM). "Heap Fetches" high =
-- vacuum is behind on this table.

-- ---------------------------------------------------------------------------
-- Covering index: make the hot SELECT index-only too, without widening the key.
-- INCLUDE columns are stored in leaf pages only; they are not part of the sort/search key.
-- ---------------------------------------------------------------------------
-- CREATE INDEX CONCURRENTLY ix_orders_instrument_created_cov
--     ON orders (instrument_id, created_at DESC) INCLUDE (status, side, quantity);
-- Trade-off: a bigger index, more write amplification, and updates to INCLUDEd columns
-- can no longer be HOT updates. Do it only for a proven hot path.

-- ---------------------------------------------------------------------------
-- Expression index: the query must use the SAME expression.
-- ---------------------------------------------------------------------------
-- Support searches by a case-insensitive client reference:
--   CREATE INDEX CONCURRENTLY ix_orders_client_ref_lower ON orders (lower(client_ref));
--   SELECT ... WHERE lower(client_ref) = lower(:ref);      -- uses it
--   SELECT ... WHERE client_ref ILIKE :ref;                -- does NOT
--
-- Same trap with timestamps: WHERE date(created_at) = '2026-12-01' cannot use an index on
-- created_at. Rewrite as a half-open range:
--   WHERE created_at >= '2026-12-01T00:00:00Z' AND created_at < '2026-12-02T00:00:00Z'

-- ---------------------------------------------------------------------------
-- Useful diagnostics
-- ---------------------------------------------------------------------------
-- Top statements by total time (needs pg_stat_statements; available on Aurora PostgreSQL):
SELECT queryid, calls, round(total_exec_time) AS total_ms, round(mean_exec_time, 2) AS mean_ms,
       rows, shared_blks_read, left(query, 120) AS query
FROM pg_stat_statements
ORDER BY total_exec_time DESC
LIMIT 10;

-- Unused indexes (pure write cost). Check on EVERY instance: readers have their own stats.
SELECT relname, indexrelname, idx_scan, pg_size_pretty(pg_relation_size(indexrelid)) AS size
FROM pg_stat_user_indexes
WHERE idx_scan = 0
ORDER BY pg_relation_size(indexrelid) DESC;

-- Tables that are mostly sequentially scanned.
SELECT relname, seq_scan, seq_tup_read, idx_scan, n_live_tup, n_dead_tup, last_autovacuum
FROM pg_stat_user_tables
ORDER BY seq_tup_read DESC
LIMIT 10;

-- Who is blocking whom right now.
SELECT blocked.pid AS blocked_pid, left(blocked.query, 60) AS blocked_query,
       blocking.pid AS blocking_pid, left(blocking.query, 60) AS blocking_query,
       now() - blocking.xact_start AS blocking_xact_age
FROM pg_stat_activity blocked
JOIN pg_stat_activity blocking ON blocking.pid = ANY (pg_blocking_pids(blocked.pid));
