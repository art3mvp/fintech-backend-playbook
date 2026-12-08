---
paths:
  - "src/main/java/com/acme/invest/order/persistence/**/*.java"
  - "src/main/resources/db/migration/**/*.sql"
---
# Persistence rules (loaded only when working on persistence code)

- JDBC via `NamedParameterJdbcTemplate`; no JPA in this service (see ADR 0003).
- Every query that can return many rows has a `LIMIT` and an index that supports its `WHERE` + `ORDER BY`. Show the `EXPLAIN` for new queries in the PR.
- Status changes use optimistic locking: `UPDATE orders SET status = :new, version = version + 1 WHERE order_id = :id AND version = :expected`; 0 rows -> `ConcurrentModificationException` mapped to 409.
- Amounts: `NUMERIC(19,4)`; quantities: `NUMERIC(19,6)`; currencies: `CHAR(3)`; timestamps: `TIMESTAMPTZ` in UTC.
- Schema changes go through the `write-flyway-migration` skill (expand/contract, no destructive change in the same release as the code that stops using a column).
