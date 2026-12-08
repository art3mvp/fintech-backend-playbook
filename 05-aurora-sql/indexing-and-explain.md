# Indexing, EXPLAIN and slow queries

Real plans for these rules are in [`snippets/sql/explain-before-after.sql`](snippets/sql/explain-before-after.sql)
(captured on PostgreSQL 16 with 1M orders).

---

## 1. The B-tree in one paragraph

A B-tree index is a sorted structure of `(key columns..., pointer to heap row)`. It answers
equality, range (`<`, `BETWEEN`), prefix `LIKE 'abc%'` (with the right collation/opclass),
`ORDER BY` on the key order, and `MIN/MAX`. Depth grows logarithmically, so a lookup touches a
handful of pages even for a billion rows. Every index slows down every INSERT and most
UPDATEs (and blocks HOT updates when an indexed column changes), so each index must earn its
keep.

Other index types worth naming:

| Type | Use in Acme |
|---|---|
| **GIN** | `jsonb` containment on `outbox.headers` or event payloads; full-text search. |
| **BRIN** | Huge append-only tables physically ordered by time (`trades.executed_at`, audit logs): tiny index storing min/max per block range. Great for "last week" scans, useless for point lookups. |
| **Hash** | Equality only; a B-tree almost always does the job. |
| **GiST / exclusion constraints** | "No overlapping validity periods for the same fee schedule". |

---

## 2. Composite indexes: column order is the whole game

Rule of thumb (often called **E-S-R**): **Equality** columns first, then **Sort** columns,
then **Range** columns.

```sql
-- Query: WHERE instrument_id = ? AND created_at >= ? ORDER BY created_at DESC
CREATE INDEX ON orders (instrument_id, created_at DESC);   -- good: one contiguous index range
CREATE INDEX ON orders (created_at DESC, instrument_id);   -- bad: walks all instruments' rows in the range
```

Measured on the seed data: the good index touched **6 pages** for the count, the bad one
**408 pages** for the same 410 rows (both were "Index Only Scan", so "it uses an index" proves
nothing).

More rules:

- **Leftmost prefix**: `(account_id, created_at, order_id)` serves `WHERE account_id = ?`,
  and `WHERE account_id = ? AND created_at > ?`, but not `WHERE created_at > ?` alone (PostgreSQL
  can sometimes skip-scan in newer versions, but do not design for it).
- After the first **range** column, further columns can only be used as filters inside the
  scanned range, not to narrow it.
- `IN (...)` on the leading column behaves like several equality probes.
- The index direction matters only for mixed orders: `ORDER BY a ASC, b DESC` needs
  `(a ASC, b DESC)` (or the exact reverse). For single-direction orders a B-tree can be
  scanned backwards.
- An index on `(a, b)` makes a separate index on `(a)` redundant (unless `(a)` must be unique).

---

## 3. Covering, partial and expression indexes

**Covering (`INCLUDE`)**: add non-key columns to the leaf pages so the query is answered by an
**Index Only Scan** without visiting the table.

```sql
CREATE INDEX CONCURRENTLY ix_orders_instrument_created_cov
    ON orders (instrument_id, created_at DESC) INCLUDE (status, side, quantity);
```

Index-only scans also need the visibility map to say "all rows on this page are visible", which
VACUUM maintains. `Heap Fetches: N` in EXPLAIN tells you how often it still had to visit the heap.

**Partial**: index only the rows a hot query cares about.

```sql
-- 3% of orders are open; this index is ~30x smaller than a full one and stays in cache.
CREATE INDEX ix_orders_open_by_instrument ON orders (instrument_id, created_at)
    WHERE status IN ('NEW', 'VALIDATED', 'ROUTED', 'PARTIALLY_FILLED');

-- Outbox: only unpublished rows. Tiny, even if the table has millions of published rows.
CREATE INDEX ix_outbox_unpublished ON outbox (id) WHERE published_at IS NULL;
```

The query's WHERE must imply the index predicate (write the same literal condition).
A partial **unique** index also expresses business rules: `UNIQUE (account_id) WHERE status = 'PENDING'`.

**Expression**: index the result of a function, and query with the identical expression.

```sql
CREATE INDEX ON orders (lower(client_ref));
SELECT * FROM orders WHERE lower(client_ref) = lower(:ref);    -- uses it
```

Common trap: `WHERE date(created_at) = '2026-12-01'` or `WHERE created_at::date = ...` cannot
use an index on `created_at`. Write a half-open range instead
(`created_at >= '2026-12-01Z' AND created_at < '2026-12-02Z'`), which also forces you to decide
*which time zone's day* you mean, an actual business question for a multi-country broker.

---

## 4. Reading EXPLAIN (ANALYZE, BUFFERS)

`EXPLAIN` shows the planner's estimate. `ANALYZE` **executes** the query and adds actual rows
and timings (wrap DML in `BEGIN; ... ROLLBACK;`). `BUFFERS` adds pages hit in cache vs read.

Read the tree **from the innermost node outwards**. For each node check:

| Field | What to look for |
|---|---|
| Node type | `Seq Scan` on a big table with a selective filter; `Index Scan` vs `Index Only Scan`; `Bitmap Heap Scan` (many scattered rows); `Nested Loop` with a large outer side; `Hash Join`; `Sort`. |
| `rows=` estimated vs `actual rows=` | Off by 10x or more = bad statistics or correlated columns. This is the root cause of most bad plans. Fix with `ANALYZE`, higher statistics target, or extended statistics (`CREATE STATISTICS`). |
| `loops=` | Actual rows and time are **per loop**. 0.05 ms x 200,000 loops = 10 s. |
| `Rows Removed by Filter` | Large = the index does not match the predicate. |
| `Buffers: shared hit / read` | Total pages touched; the best hardware-independent cost measure. `read` = from storage (on Aurora: network I/O to the storage layer). |
| `Sort Method: external merge Disk:` | Sort spilled to disk; `work_mem` too small for this sort, or sort a smaller set. |
| `Hash ... Batches: > 1` | Hash join spilled to disk. |
| Planning vs Execution time | Planning time high on very complex queries or many partitions without pruning. |

Use `auto_explain` (log plans of statements slower than X) and `pg_stat_statements` (top queries
by total time) in production; on Aurora both are available as extensions/parameters, and
AWS's Performance Insights / Database Insights tooling shows top SQL by load (check the
current product naming and features in the AWS docs).

---

## 5. Common causes of slow queries (checklist)

1. **Missing or wrong-order index** (Section 2).
2. **Function or cast on the indexed column**: `lower(col)`, `col::date`, implicit casts
   (comparing a `text` column with a numeric parameter, or a `uuid` with a `varchar` bind).
3. **Leading wildcard**: `LIKE '%ACME%'` cannot use a B-tree (use trigram GIN if needed).
4. **OFFSET pagination** on deep pages (Section 6).
5. **N+1 queries** from the ORM: 1 query for orders + 1 per order for trades. Each is fast; the
   sum is not. Visible as thousands of identical statements in `pg_stat_statements`.
6. **Stale statistics** after bulk loads, leading to a bad join order (estimated 1 row, actual
   1M -> nested loop disaster). Run `ANALYZE` after backfills.
7. **Bloat** from long-running transactions blocking vacuum (see isolation doc, MVCC).
8. **Lock waits**, not CPU: the query is fast but waits behind a lock. Look at
   `pg_stat_activity.wait_event_type = 'Lock'` and `pg_blocking_pids()`.
9. **Fetching too much**: `SELECT *` of wide rows, returning 50k rows to page in Java,
   loading entities when a projection would do.
10. **Partitioned table without partition pruning**: the query does not filter on the partition
    key, so every partition is scanned.
11. **Type mismatch from the driver**: e.g. a parameter bound as `varchar` against a `CHAR(3)` or
    `uuid` column can disable index use; check the plan's `Index Cond` shows the cast where you expect.
12. **Hot reads on the writer**: reporting queries competing with order placement. Move them to
    a reader or an analytics store.

---

## 6. Keyset vs OFFSET pagination

```sql
-- OFFSET: reads and discards :offset rows, every time. Page 1,000 of 50 = 50,000 rows of work.
-- Rows inserted meanwhile shift the window: users see duplicates or miss rows.
SELECT ... FROM orders WHERE account_id = ? ORDER BY created_at DESC, order_id DESC
LIMIT 50 OFFSET 50000;

-- Keyset (seek): start right after the last row seen. Constant cost per page, stable under inserts.
SELECT ... FROM orders
WHERE account_id = ? AND (created_at, order_id) < (?, ?)
ORDER BY created_at DESC, order_id DESC
LIMIT 50;
```

Requirements: a **total order** (add a unique tie-breaker like `order_id`), an index matching
`(filter columns, sort columns)`, and an **opaque cursor** in the API (`nextCursor`,
see `OrderPageCursor`). Trade-off: no "jump to page 37" and no cheap total count, which mobile
"infinite scroll" order history does not need anyway. If the product insists on a total, return
an approximate one or cap it ("10,000+").
