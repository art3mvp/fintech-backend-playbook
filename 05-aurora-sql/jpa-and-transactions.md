# From Java: JPA/Hibernate, @Transactional, HikariCP, migrations, and choosing a data access style

Code: [`OrderEntity`](snippets/src/main/java/com/acme/invest/order/domain/OrderEntity.java),
[`OrderRepository`](snippets/src/main/java/com/acme/invest/order/persistence/OrderRepository.java),
[`CashReservationService`](snippets/src/main/java/com/acme/invest/portfolio/cash/CashReservationService.java),
[`DataSourceRoutingConfig`](snippets/src/main/java/com/acme/invest/config/DataSourceRoutingConfig.java),
[`application.yaml`](snippets/src/main/resources/application.yaml).

---

## 1. JPA/Hibernate essentials you must be able to explain

- **Persistence context** (the `EntityManager`/Hibernate `Session`): a first-level cache and an
  identity map for one transaction. Loading the same id twice returns the same Java object.
- **Dirty checking**: at flush, Hibernate compares each managed entity with a snapshot taken at
  load time and issues UPDATEs for changes. You never call `save()` on a managed entity to update
  it; changing a field inside the transaction is enough. Cost: snapshots double memory, and
  flushing thousands of managed entities is slow.
- **Flush** happens before commit, before a query that might be affected (AUTO mode), or on
  `flush()`. SQL errors such as constraint violations therefore often surface at commit, far
  from the line that caused them. Call `flush()` explicitly when you need the error at a known point.
- **Entity states**: transient (new), managed, detached (after the context closes), removed.
  `merge()` copies a detached object's state onto a managed copy (a SELECT first if not loaded).

## 2. Pitfalls and how to defend against each

### N+1 queries

```java
// 1 query for 50 orders + 50 queries for their fills, if Order had a lazy @OneToMany fills:
orders.findByAccountId(accountId).forEach(o -> o.getFills().size());
```

Fixes, in order of preference:

1. **Do not map the association at all**: reference other aggregates by id (our `OrderEntity`
   has `accountId`, `instrumentId`, no `@ManyToOne`). Query what the screen needs.
2. **DTO projection** for read screens (`OrderSummary` record via JPQL constructor expression):
   one query, only the columns needed, no dirty checking.
3. **`JOIN FETCH` / `@EntityGraph`** when you really need the graph. Do not combine with
   pagination on a collection fetch: Hibernate paginates in memory (we set
   `fail_on_pagination_over_collection_fetch: true` to make that an error).
4. **`default_batch_fetch_size`**: lazy loads go out as `WHERE id IN (...)` batches.
   Turns N+1 into N/50+1. A safety net, not a design.

Detect it: Hibernate statistics or a test that asserts the statement count; in production,
`pg_stat_statements` showing one statement with a huge `calls` count.

### Lazy loading and `LazyInitializationException`

Lazy associations are proxies that load on first access, which requires an open session.
Accessing them after the transaction ended throws. The wrong fix is making everything EAGER
(every load drags the whole graph, often with N+1 again). The right fix is to fetch what the
use case needs inside the transaction (fetch join, projection) and return DTOs.

### Open Session in View (`spring.jpa.open-in-view`)

Spring Boot enables it by default (and logs a warning). It keeps the session (and potentially a
DB connection) open for the whole HTTP request, including JSON serialisation, so lazy loading
"works" in controllers. Costs: hidden queries outside the service layer, connections held during
slow client I/O, pool exhaustion under load. **Set it to `false`** in every service.

### `@Version` (optimistic locking)

Hibernate appends `AND version = ?` to UPDATE/DELETE and increments it. 0 rows -> 
`OptimisticLockException` (Spring: `ObjectOptimisticLockingFailureException`). Expose the version
as an ETag so a client's stale amend gets **409/412** instead of silently overwriting.
Use the wrapper type (`Long`) so Spring Data can tell new from existing entities with assigned ids.

### Batch inserts

Enable `hibernate.jdbc.batch_size`, `order_inserts`, `order_updates`, and for PostgreSQL the
driver flag `reWriteBatchedInserts=true` (rewrites a batch into multi-row INSERTs).
**`GenerationType.IDENTITY` disables insert batching** in Hibernate, because it must execute each
INSERT to learn the id. Use application-assigned UUIDs (as here) or a `SEQUENCE` with a pooled
optimizer (`allocationSize` > 1). For large imports, `flush()` and `clear()` every N entities so
the persistence context does not grow without bound, or skip JPA and use JDBC batch / `COPY`.

### `equals`/`hashCode` on entities

- Never use all fields (they change; lazy fields trigger loads; collections recurse).
- With a **database-generated id**, the id is null before persist, so an entity's hash changes
  after save and it gets "lost" inside a `HashSet`. Common workaround: equal by id when non-null,
  constant `hashCode()` per class.
- With an **application-assigned id** (our UUID), use the id for both, from construction.
- Use `instanceof` and getters (not `getClass()` and fields) so Hibernate proxies compare correctly.
- No Lombok `@Data` on entities (generates all-field equals/hashCode/toString).

### Others worth one sentence each

- `@Enumerated(EnumType.ORDINAL)` (the default!) stores positions; inserting an enum constant
  in the middle corrupts the meaning of existing rows. Always `STRING`.
- `CascadeType.REMOVE`/`orphanRemoval` on large collections loads and deletes rows one by one.
- `saveAll()` on 100k entities in one transaction: memory, long transaction, replica lag.
- Bidirectional associations: keep both sides in sync in helper methods; the owning side
  (the one with the FK) is the one that is persisted.
- `ddl-auto: update/create` in production: never. Flyway owns the schema; Hibernate `validate`s.

---

## 3. `@Transactional` semantics

### It is a proxy

Spring wraps the bean in a proxy; the transaction starts when a call **enters through the
proxy**. Consequences:

- **Self-invocation does not work**: `this.reserve()` from another method of the same class
  bypasses the proxy, so the annotation on `reserve()` is ignored. Fix: move it to another bean,
  or put the boundary on the outer method.
- Only **public** methods are intercepted reliably with interface/CGLIB proxies (newer Spring
  versions also support protected/package-private for class proxies; do not rely on it).
- Calling a `@Transactional` method from a constructor or `@PostConstruct` happens before the
  proxy is in place.

### Propagation

| Propagation | Behaviour | Typical use |
|---|---|---|
| `REQUIRED` (default) | Join the current transaction, or start one. | Almost everything. |
| `REQUIRES_NEW` | Suspend the current transaction and start an independent one (**a second connection**). | Audit/attempt log that must persist even if the outer transaction rolls back. Danger: N threads each holding 1 connection and waiting for a 2nd = **pool deadlock** when the pool is small. |
| `NESTED` | Savepoint inside the current transaction; roll back to it on failure. | Partial retry within one transaction. Supported with JDBC savepoints (`DataSourceTransactionManager`); support with JPA is limited, check the docs before relying on it. |
| `MANDATORY` | Throw if there is no current transaction. | Repository/DAO methods that must never run standalone (e.g. ledger posting). |
| `SUPPORTS` | Join if present, otherwise run without one. | Rare. |
| `NOT_SUPPORTED` | Suspend any transaction, run without. | Long non-transactional work called from a transactional context. |
| `NEVER` | Throw if a transaction exists. | Guard for code that calls remote services (must not hold DB locks). |

### Isolation

`@Transactional(isolation = Isolation.SERIALIZABLE)` sets the level when the transaction
**starts**. When joining an existing transaction it is ignored (the outer one wins). If you
raise the level, also add a retry around the call (see isolation doc).

### Rollback rules

- Default: roll back on **unchecked** exceptions (`RuntimeException`, `Error`); **commit** on
  checked exceptions. A checked `InsufficientFundsException` would commit half the work.
  Make domain exceptions unchecked, or use `rollbackFor = Exception.class`.
- Catching an exception inside a `REQUIRED` inner method that the proxy already marked
  rollback-only leads to `UnexpectedRollbackException` at the outer commit: the transaction was
  doomed even though your code swallowed the error.
- `noRollbackFor` for expected business outcomes that should still commit (e.g. persist the
  rejected order with status REJECTED).

### `readOnly = true`

- Hibernate: sets flush mode to manual and skips dirty-checking snapshots: less memory and CPU.
- JDBC: `Connection.setReadOnly(true)`; PostgreSQL then rejects writes in that transaction.
- In our setup: **routes the transaction to the reader pool** via `LazyConnectionDataSourceProxy`
  (`setReadOnlyDataSource`, Spring Framework 6.1.2+). Mark only queries that tolerate replica lag
  as read-only; a read that feeds a money decision must use the writer.

### Other attributes and tools

- `timeout` (seconds): the transaction is marked for rollback after it; pair with
  `statement_timeout` and `lock_timeout` on the database side.
- `TransactionTemplate` for programmatic boundaries (loops, batching, retries) like the
  `OutboxPoller`.
- `@TransactionalEventListener(phase = AFTER_COMMIT)` runs after commit, but if the process
  dies in between, the event is lost. For anything that must reach Kafka, use the outbox.

---

## 4. HikariCP sizing

A connection is a PostgreSQL **backend process** with its own memory. More connections than the
database can run concurrently only adds context switching and lock contention; throughput goes
**down**.

How to size (say this as a procedure, not a magic number):

1. **Budget from the database side**: `max_connections` of the instance (on Aurora derived from
   the instance class memory by the default parameter group; check the docs for your class),
   minus headroom for admin, monitoring, migrations and failover reconnect storms.
2. **Divide by the number of clients**: `pods x pool size` per service, summed over services
   sharing the cluster. 3 services x 12 pods x 10 = 360 connections to one writer.
   Autoscaling multiplies this: compute it at **max** replicas.
3. **Start small** per pod: HikariCP's own pool-sizing guidance suggests a starting point around
   `(CPU cores x 2) + effective spindle count` **of the database server**, and most services
   need far fewer than they configure. Then measure: `hikaricp_connections_pending` > 0 and
   `connection-timeout` errors mean too small or slow queries; idle connections mean too big.
4. **Fixed size** (`minimum-idle = maximum-pool-size`) avoids ramp-up latency spikes.
5. `max-lifetime` below any network/DB idle timeouts, so the pool retires connections before
   something in between kills them silently; also rotates connections across readers and picks
   up DNS changes after failover.
6. With **virtual threads**, thousands of concurrent requests can try to borrow a connection:
   the pool (or a semaphore) becomes the real concurrency limiter. That is fine and desirable;
   do not "fix" it by raising the pool to match the thread count.

When the arithmetic does not fit (Lambda, many small services, spiky autoscaling), put
**RDS Proxy** in front of Aurora to multiplex many client connections over fewer DB connections.

---

## 5. Schema migrations: Flyway / Liquibase and zero downtime

| | Flyway | Liquibase |
|---|---|---|
| Format | Plain versioned SQL files (`V3__...sql`), Java migrations | Changelogs (XML/YAML/JSON/SQL) of changesets |
| Mental model | Ordered scripts, applied once, checksummed | Changesets with ids, preconditions, rollback blocks |
| Strength | Simple, SQL is the source of truth, easy review | DB-agnostic abstractions, generated rollbacks, diff tools |
| Choose when | One engine (PostgreSQL), SQL-literate team | Multi-vendor products, need declarative rollbacks |

Either way: migrations run **once per deploy** (app startup with a lock, or a dedicated
job/init container before the rollout), are **immutable** once applied (fix forward with a new
version), and are **reviewed like code**.

### Zero-downtime rules (rolling deploys run old and new code side by side)

1. Every migration must be compatible with **both** the currently running app version and the
   new one. That is the whole idea of **expand/contract**:
   - *Expand*: add nullable columns/new tables/new indexes; dual-write or sync trigger.
   - *Migrate*: backfill in batches; switch reads to the new structure.
   - *Contract*: in a later release, remove the old column/table.
   See `V4__expand_orders_client_ref.sql` and `V5__contract_orders_client_order_id.sql`.
2. Never `RENAME` a column or table, or change a type, in one step on a live table.
3. `SET lock_timeout` on every DDL migration; fail fast and retry rather than queueing.
4. `CREATE INDEX CONCURRENTLY` (outside a transaction: Flyway `executeInTransaction=false`).
5. Add constraints as `NOT VALID`, then `VALIDATE CONSTRAINT` separately (weaker lock).
6. `ADD COLUMN ... DEFAULT <constant>` is instant on PostgreSQL 11+; a **volatile** default
   (`DEFAULT gen_random_uuid()`, `clock_timestamp()`) rewrites the whole table.
7. Changing a column type (e.g. `INT` to `BIGINT`) rewrites the table: do it as
   new column + backfill + swap.
8. Large backfills are application jobs in small committed batches, not one huge `UPDATE`
   (long transaction = locks, bloat, replica lag).
9. Dropping a column the old code still SELECTs by name breaks it; with JPA, every mapped
   column is "used". Remove the mapping in release N, drop the column in release N+1.

---

## 6. JPA vs jOOQ vs JdbcClient

| | Spring Data JPA / Hibernate | jOOQ | Spring `JdbcClient` (Spring 6.1+) |
|---|---|---|---|
| Model | Objects and a persistence context; SQL is generated | Type-safe SQL DSL generated from the schema | Plain SQL strings with named parameters |
| Best at | Aggregates with behaviour and state transitions; simple CRUD; optimistic locking out of the box | Complex queries (window functions, CTEs, upserts) with compile-time checks against the real schema | Targeted, performance-critical statements; set-based updates; small services |
| Pitfalls | N+1, lazy loading, hidden flushes, magic | Code generation in the build; commercial licence for some commercial databases (check jOOQ licensing) | No compile-time checking of SQL; manual mapping (helped by record mapping) |
| In Acme | `OrderEntity` lifecycle in order-service | Reporting/P&L queries if they grow complex | Cash reservation, outbox poller, ledger postings |

They coexist in one service and one transaction: `JdbcClient` and JPA share the same
connection inside a `@Transactional` method (the JPA transaction manager exposes it). Rule
that keeps it sane: **after a JDBC write to a table that JPA also manages, do not keep using
stale managed entities of that table in the same persistence context** (flush before, clear or
reload after).

Same query in the three styles:

```java
// JPA (JPQL)
@Query("select o from OrderEntity o where o.accountId = :acc and o.status in :statuses")
List<OrderEntity> findOpen(UUID acc, Collection<OrderStatus> statuses);

// jOOQ (generated ORDERS table class)
dsl.selectFrom(ORDERS)
   .where(ORDERS.ACCOUNT_ID.eq(acc).and(ORDERS.STATUS.in("NEW", "VALIDATED", "ROUTED")))
   .orderBy(ORDERS.CREATED_AT.desc())
   .fetch();

// JdbcClient
jdbc.sql("SELECT * FROM orders WHERE account_id = :acc AND status IN (:statuses) ORDER BY created_at DESC")
    .param("acc", acc)
    .param("statuses", List.of("NEW", "VALIDATED", "ROUTED"))
    .query(OrderRow.class)
    .list();
```
