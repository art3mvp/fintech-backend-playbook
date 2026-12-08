# 05 - Relational databases at senior level: Amazon Aurora (PostgreSQL)

## What you must be able to say

1. Aurora separates compute from a shared, multi-AZ, log-structured storage volume: one writer, up to 15 readers on the same data, fast failover by promoting a reader, and replica lag that is small but **never zero**.
2. Correctness under concurrency is a design decision: I know which anomaly each isolation level allows in PostgreSQL, and I prevent races with constraints, conditional updates, row locks or `@Version`, not with hope.
3. Money lives in `NUMERIC` and a double-entry ledger with database-enforced invariants; events leave through a transactional outbox; every write API is idempotent.
4. I design indexes from the queries (equality, then sort, then range), prove them with `EXPLAIN (ANALYZE, BUFFERS)`, and paginate with keysets.
5. From Spring I control transactions, connection pools and migrations explicitly: no open-in-view, sized Hikari pools, read-only routing only where lag is acceptable, expand/contract migrations.

---

## Contents of this directory

| File | What it covers |
|---|---|
| this `README.md` | Aurora architecture, schema design, scaling, SQL vs DynamoDB, red flags, interview Q&A |
| [`isolation-and-locking.md`](isolation-and-locking.md) | ACID, anomalies, isolation levels in PostgreSQL, MVCC, row/advisory locks, optimistic vs pessimistic, deadlocks |
| [`indexing-and-explain.md`](indexing-and-explain.md) | B-tree, composite order, covering/partial/expression indexes, reading EXPLAIN, slow-query checklist, keyset pagination |
| [`jpa-and-transactions.md`](jpa-and-transactions.md) | Hibernate pitfalls, `@Transactional` semantics, HikariCP sizing, Flyway/Liquibase and zero-downtime migrations, JPA vs jOOQ vs JdbcClient |
| [`snippets/src/main/resources/db/migration/`](snippets/src/main/resources/db/migration/) | Flyway V1 schema + V2-V5 safe-migration and expand/contract examples |
| [`snippets/sql/queries.sql`](snippets/sql/queries.sql) | Window functions, CTEs, upserts, P&L, keyset, idempotency, ledger reconciliation |
| [`snippets/sql/explain-before-after.sql`](snippets/sql/explain-before-after.sql) | Real plans before/after an index, wrong column order, diagnostics queries |
| [`snippets/sql/seed-demo-data.sql`](snippets/sql/seed-demo-data.sql) | 1M-order dataset to reproduce the plans locally |
| [`OrderEntity.java`](snippets/src/main/java/com/acme/invest/order/domain/OrderEntity.java) | Entity with `@Version`, assigned UUID, safe equals/hashCode |
| [`OrderRepository.java`](snippets/src/main/java/com/acme/invest/order/persistence/OrderRepository.java) | Pessimistic lock (wait / NOWAIT), keyset pagination, DTO projection |
| [`CashReservationService.java`](snippets/src/main/java/com/acme/invest/portfolio/cash/CashReservationService.java) | Atomic cash reservation + ledger + outbox, race explained |
| [`OutboxPoller.java`](snippets/src/main/java/com/acme/invest/outbox/OutboxPoller.java) | `FOR UPDATE SKIP LOCKED` outbox relay to Kafka |
| [`DataSourceRoutingConfig.java`](snippets/src/main/java/com/acme/invest/config/DataSourceRoutingConfig.java) + [`application.yaml`](snippets/src/main/resources/application.yaml) | Writer/reader routing, Hikari and Hibernate settings |
| [`snippets/src/test/...`](snippets/src/test/java/com/acme/invest/) | Testcontainers PostgreSQL tests: concurrency, idempotency, optimistic lock, keyset |

All SQL in this directory was executed against PostgreSQL 16 (migrations, cookbook queries,
EXPLAIN plans, the concurrency behaviour described). Aurora-specific numbers are taken from the
AWS documentation at the time of writing; AWS changes limits often, so re-check before quoting
them in an interview.

---

## 1. Aurora architecture

### 1.1 The picture

```mermaid
flowchart TB
    subgraph Clients
        ECS["order-service / portfolio-service<br/>(ECS/EKS, HikariCP pools)"]
        L["Lambda functions"]
    end
    PROXY["RDS Proxy<br/>(pooling, multiplexing,<br/>failover-aware)"]
    subgraph Cluster["Aurora PostgreSQL cluster (one Region)"]
        CE(["Cluster endpoint<br/>(always the writer)"])
        RE(["Reader endpoint<br/>(DNS across readers)"])
        W["Writer instance<br/>AZ-a"]
        R1["Reader 1<br/>AZ-b"]
        R2["Reader 2<br/>AZ-c"]
        subgraph Storage["Shared cluster volume: copies in 3 AZs, grows automatically"]
            S1[("AZ-a")]
            S2[("AZ-b")]
            S3[("AZ-c")]
        end
    end
    ECS -->|writes + critical reads| CE
    ECS -->|"@Transactional(readOnly=true)"| RE
    L --> PROXY --> CE
    CE --> W
    RE --> R1
    RE --> R2
    W -->|"redo log records"| Storage
    W -.->|"cache invalidation stream"| R1
    W -.-> R2
    R1 -->|reads pages| Storage
    R2 -->|reads pages| Storage
```

### 1.2 Shared distributed storage: why Aurora is not "RDS with more replicas"

- In plain PostgreSQL (and RDS for PostgreSQL) each instance owns its disk; replicas replay the
  WAL stream onto their own full copy of the data.
- In Aurora the **compute instances do not own the data**. There is one **cluster volume**,
  replicated across **three Availability Zones** by the storage service, which grows
  automatically (up to a per-version maximum; the docs list 256 TiB for recent versions).
- The writer sends **log records** to the storage layer instead of writing full data pages;
  storage nodes materialise pages from the log. Less write I/O over the network, and crash
  recovery does not need a long WAL replay on the instance.
- **Readers read the same volume.** Adding a reader does not copy the database: it boots, attaches
  and serves. The writer also streams changes to readers so they can update or invalidate pages
  in their buffer cache.
- Up to **15 Aurora Replicas** per cluster. AWS describes reader lag as usually well under
  100 ms after a write, varying with the write rate (Aurora replication docs). It is still lag:
  design for it.

### 1.3 Endpoints

| Endpoint | Points to | Use |
|---|---|---|
| **Cluster (writer) endpoint** | Current writer; DNS is repointed on failover | All writes, and reads that must see the latest data |
| **Reader endpoint** | DNS-level distribution across readers | Read-only traffic that tolerates lag. Balances **connections**, not queries; long-lived pools can stick to one reader |
| **Custom endpoints** | A subset of instances you choose | E.g. a bigger reader reserved for reporting, isolated from the app's readers |
| **Instance endpoints** | One specific instance | Diagnostics; avoid in apps (breaks on failover) |

### 1.4 Failover

- If the writer fails, Aurora **promotes a reader** (chosen by promotion tier, then size) and
  repoints the cluster endpoint. With no readers, Aurora must recreate the instance, which is
  much slower: **production clusters need at least one reader in another AZ**, of the same
  instance class as the writer so it can carry the load after promotion.
- What the application sees: in-flight transactions fail, existing connections break, and
  for a short window new connections fail or hit the old address. Your code must:
  - retry **idempotent** operations (our APIs carry idempotency keys for exactly this);
  - not cache DNS for long in the JVM (`networkaddress.cache.ttl`);
  - let the pool evict broken connections and reconnect (Hikari does; `max-lifetime` bounds
    stale ones);
  - optionally use the **AWS Advanced JDBC Wrapper** (failover-aware, knows the cluster topology)
    or **RDS Proxy** (keeps client connections open while it reconnects to the new writer).
- I do not quote failover times: they depend on engine version, instance size and client
  behaviour. Measure them with a **fault-injection test** (`failover-db-cluster`) in staging.

### 1.5 Replication lag: what actually goes wrong

1. User places an order (writer), the app redirects to "My orders", which reads from a replica:
   **the order is missing**. Classic read-your-writes violation.
2. A risk check reads cash from a replica and approves an order the writer would reject.
3. A job reads "unpublished outbox rows" from a replica and publishes duplicates.

Rule: **anything feeding a decision that moves money or changes state reads from the writer.**
Replicas serve screens and reports that tolerate being a moment behind. See Section 4.

### 1.6 Aurora Serverless v2

- Capacity is measured in **ACUs** (Aurora Capacity Units). Each Serverless v2 instance scales
  between a min and max ACU you set, in fine-grained steps, while staying online.
- It is an **instance class** (`db.serverless`), not a different product: one cluster can mix
  provisioned and serverless instances (e.g. provisioned writer, serverless readers for spiky
  reporting).
- **Scaling to zero**: since late 2024 the minimum can be **0 ACUs**, enabling **automatic pause**
  after an idle period (configurable, default 300 seconds per the docs). Resuming typically takes
  about 15 seconds, and longer after more than a day paused, so client connect timeouts must allow
  for it. Any open user connection prevents pausing, **including RDS Proxy's connections**, and
  Global Database / logical replication keep some instances awake. Good for dev/test and rarely
  used internal tools; not for an order path.
- Trade-offs: you pay a premium per unit of capacity versus provisioned at steady high load;
  `max_connections` and buffer cache depend on the max ACU; scaling up takes time, so set the
  minimum to cover the baseline (and the cache you want warm). Check the current
  engine-version requirements in the docs.

### 1.7 Aurora Global Database

- One **primary** cluster (read/write) in one Region, up to **10 secondary** clusters in other
  Regions (current docs), replicated at the storage layer with latency **typically under a second**.
- Use cases: disaster recovery across Regions, and low-latency **local reads** for users in
  other Regions (EU and US customers of Acme reading portfolio data locally).
- **Switchover** (planned): moves the primary to another Region with no data loss. **Failover**
  (unplanned, primary Region down): promotes a secondary; anything not yet replicated is lost, so
  RPO is small but non-zero. The docs describe low RPO/RTO qualitatively; measure yours.
- **Write forwarding**: a secondary can forward writes to the primary. Convenient, but every
  write pays a cross-Region round trip, and read-after-write consistency settings matter.
- It is not multi-master: writes still go to one Region. For active-active multi-Region writes,
  see Aurora DSQL below (or DynamoDB global tables).
- Data residency: replicating EU customer data to a US Region is a legal question before it is a
  technical one.

### 1.8 RDS Proxy (and why it matters with Lambda)

The problem: every Lambda execution environment that touches the DB opens its own connection.
A burst to 1,000 concurrent executions means 1,000 connections, each a PostgreSQL backend process,
plus connection setup cost (TLS, auth) on every cold start. The database runs out of
connections or memory before it runs out of CPU.

RDS Proxy:

- Keeps a **pool of DB connections** and **multiplexes** many client connections over them
  (a DB connection is reused between transactions of different clients).
- Queues or throttles clients beyond the configured limits instead of letting them overload
  the database.
- **Pinning**: if a session changes state the proxy cannot safely share (session-level `SET`,
  temporary tables, session advisory locks, prepared statements in some cases, statements larger
  than 16 KB per the docs), the client is pinned to one DB connection and multiplexing is lost.
  Watch the pinning metrics; prefer `SET LOCAL` inside transactions.
- During **failover** it keeps client connections open and reconnects to the new writer.
- Auth: can require **IAM authentication** from clients and use **Secrets Manager** credentials
  to the DB, so Lambdas hold no DB passwords.
- Side effects: an extra hop of latency, cost, and it keeps Serverless v2 instances from pausing.

Alternatives for Lambda: the **RDS Data API** (HTTP calls, no connection management; check the
current engine/version support and limits), or moving the hot path to a container service with
a proper pool.

### 1.9 Aurora vs plain RDS for PostgreSQL

| | RDS for PostgreSQL | Aurora PostgreSQL |
|---|---|---|
| Storage | EBS volume per instance | Shared cluster volume across 3 AZs, auto-growing |
| HA | Multi-AZ standby (sync replica, not readable in the classic setup; readable-standby options exist, check docs) | Promote one of the readers |
| Read replicas | Async WAL-based, each with its own storage | Up to 15 on shared storage, low lag |
| Replica creation | Copies data | Attaches to the volume |
| Engine versions/extensions | Closer to community PostgreSQL, newer majors often earlier | Aurora-specific features (fast cloning, Global Database, Serverless v2, Limitless, I/O-Optimized) |
| Cost model | Instance + provisioned storage/IOPS | Instance + storage + I/O (Standard) or no per-I/O charge at a higher price (**I/O-Optimized**) |
| Choose when | Small/simple workloads, cost sensitivity, need community-PostgreSQL parity | Read scaling, fast failover, large volumes, Global Database, serverless |

On cost: Aurora **Standard** bills I/O requests; **I/O-Optimized** removes the per-I/O charge
for a higher instance/storage price. AWS publishes guidance on when I/O-heavy clusters save
money with I/O-Optimized; check the current pricing page and your CloudWatch I/O metrics
before switching.

### 1.10 Backups, PITR, cloning

- **Automated backups are continuous and incremental**, with no performance impact, stored in S3.
  Retention **1 to 35 days**.
- **Point-in-time restore** to any moment in the retention window (the latest restorable time is
  typically within about 5 minutes of now). A restore **creates a new cluster**: your app does
  not "roll back", you point it (or a data-repair job) at the restored copy.
- **Manual snapshots** do not expire and survive cluster deletion; copy them to another Region/
  account for disaster recovery and ransomware protection (AWS Backup can manage this).
- **Fast cloning** creates a copy-on-write clone of the volume quickly: ideal to rehearse a
  risky migration on production-sized data or to give analysts an isolated copy.
- Backtrack (rewinding a cluster in place) exists for Aurora **MySQL** only; for PostgreSQL the
  answer is PITR to a new cluster.
- A backup you never restored is a hope. Schedule restore drills and measure the time.

### 1.11 IAM database authentication

- The app calls the AWS SDK to generate a **signed auth token** (valid **15 minutes**) and uses it
  as the password; the DB user is granted the `rds_iam` role (after which password login for
  that user stops working).
- Benefits: no long-lived DB passwords, access controlled by IAM roles of the task/pod/Lambda,
  CloudTrail audit. TLS is used for the connection.
- The token only matters at **connect** time; existing pooled connections keep working after it
  expires. Pools need a hook to generate a fresh token for new connections (the AWS Advanced JDBC
  Wrapper has an IAM plugin).
- Not for very high connection-rate workloads (token generation and verification cost on every
  connect): put RDS Proxy in front and use IAM to the proxy.
- Alternative: Secrets Manager with automatic rotation.

### 1.12 Newer options: Aurora DSQL and Aurora Limitless Database

**Aurora DSQL** (generally available; single-Region and multi-Region clusters):

- Serverless, distributed SQL database, PostgreSQL-compatible, designed for active-active
  multi-Region with strong consistency. AWS advertises up to 99.99% (single-Region) and 99.999%
  (multi-Region) availability.
- Concurrency is **optimistic**: transactions do not block on locks; conflicts are detected at
  commit and returned as serialization errors, so **every client needs retry logic**. Isolation is
  fixed at PostgreSQL REPEATABLE READ. No deadlocks by construction.
- Current documented differences that hit this design directly: **no PL/pgSQL** (our ledger
  constraint trigger would move to the application), **no triggers** in the usual sense, **no
  temporary tables**, no `TRUNCATE`, indexes via `CREATE INDEX ASYNC`, DDL and DML in separate
  transactions, and a cap on rows modified per transaction (3,000 at the time of writing).
- Fit for Acme: candidate for globally active, simple, high-availability workloads (e.g. a
  multi-Region user/profile or idempotency store). Not a drop-in target for a schema that relies
  on triggers, long batch transactions or pessimistic locking. Re-check the compatibility page:
  this service is evolving quickly.

**Aurora PostgreSQL Limitless Database** (announced generally available in late 2024):

- Horizontal **write** scaling inside Aurora. A **DB shard group** replaces the usual writer:
  **routers** accept connections, hold the metadata and coordinate distributed transactions;
  **shards** are Aurora PostgreSQL instances holding parts of the data.
- Table types: **sharded** (hash-partitioned on a **shard key**), **reference** (small tables copied
  to every shard, e.g. currencies, instruments), **standard** (all on one shard).
  **Collocated** sharded tables share a shard key so joins on it stay on one shard.
- For Acme, the natural shard key is `account_id`: orders, trades, positions, cash and ledger of
  one account collocated, so the cash reservation stays a single-shard transaction.
- Cost of admission: choosing a shard key forever, cross-shard queries/transactions are slower,
  and some features are restricted (read the requirements and limitations page). Reach for it
  only after the single-writer options are exhausted (Section 4).

---

## 2. SQL fundamentals (summary; details in [isolation-and-locking.md](isolation-and-locking.md))

| Anomaly | READ COMMITTED (PG default) | REPEATABLE READ (PG) | SERIALIZABLE (PG) |
|---|---|---|---|
| Dirty read | prevented | prevented | prevented |
| Non-repeatable read | **possible** | prevented | prevented |
| Phantom | **possible** | prevented (snapshot) | prevented |
| Lost update (read-modify-write) | **possible** | prevented (40001 error) | prevented (40001 error) |
| Write skew | **possible** | **possible** | prevented (40001 error) |

- **MVCC**: an UPDATE writes a new row version; readers use snapshots and never block writers.
  The price is VACUUM, bloat and the danger of long-running transactions.
- **Locks**: `FOR UPDATE` (serialise on a row), `NOWAIT` (fail fast), `SKIP LOCKED` (work queues),
  advisory locks (application mutexes; use the transaction-scoped variants).
- **Optimistic** (`@Version`) for low contention and user think-time; **pessimistic** for short,
  hot critical sections; **atomic conditional statements** whenever the rule fits in a WHERE clause.
- **Deadlocks**: consistent lock ordering, short transactions, retry 40P01/40001 at the boundary.

---

## 3. Schema design for Acme Invest

Full DDL: [`V1__core_schema.sql`](snippets/src/main/resources/db/migration/V1__core_schema.sql).

```mermaid
erDiagram
    CURRENCIES ||--o{ ACCOUNTS : "base currency"
    CURRENCIES ||--o{ INSTRUMENTS : "trades in"
    ACCOUNTS ||--o{ ORDERS : places
    INSTRUMENTS ||--o{ ORDERS : "for"
    ORDERS ||--o{ TRADES : "filled by"
    ACCOUNTS ||--o{ POSITIONS : holds
    INSTRUMENTS ||--o{ POSITIONS : "of"
    INSTRUMENTS ||--o{ INSTRUMENT_PRICES : "priced by"
    ACCOUNTS ||--o{ CASH_BALANCES : "has (per currency)"
    ACCOUNTS ||--o{ LEDGER_ACCOUNTS : owns
    LEDGER_ACCOUNTS ||--o{ POSTINGS : "debited/credited"
    JOURNAL_ENTRIES ||--|{ POSTINGS : "balanced legs"
    ACCOUNTS ||--o{ IDEMPOTENCY_KEYS : "scopes"

    CURRENCIES {
        char3 code PK
        smallint minor_units
    }
    ACCOUNTS {
        uuid account_id PK
        uuid customer_id
        char2 country
        char3 base_currency FK
        text status
        bigint version
    }
    INSTRUMENTS {
        uuid instrument_id PK
        char12 isin UK
        char4 mic
        char3 currency FK
    }
    ORDERS {
        uuid order_id PK
        uuid account_id FK
        uuid instrument_id FK
        text client_ref "UK with account_id"
        text side
        text order_type
        numeric quantity
        numeric limit_price
        numeric reserved_amount
        numeric filled_quantity
        text status
        timestamptz created_at
        bigint version
    }
    TRADES {
        uuid trade_id PK
        timestamptz executed_at PK "partition key"
        uuid order_id FK
        text exec_id "UK with executed_at"
        numeric quantity
        numeric price
    }
    POSITIONS {
        uuid account_id PK
        uuid instrument_id PK
        numeric quantity
        numeric avg_cost
        bigint version
    }
    INSTRUMENT_PRICES {
        uuid instrument_id PK
        timestamptz as_of PK
        numeric price
    }
    CASH_BALANCES {
        uuid account_id PK
        char3 currency PK
        numeric available
        numeric reserved
    }
    LEDGER_ACCOUNTS {
        bigint ledger_account_id PK
        uuid account_id FK "null for house accounts"
        text kind
        char3 currency
    }
    JOURNAL_ENTRIES {
        uuid journal_id PK
        text journal_type
        uuid reference_id "UK with type"
    }
    POSTINGS {
        bigint posting_id PK
        uuid journal_id FK
        bigint ledger_account_id FK
        numeric amount "signed"
    }
    OUTBOX {
        bigint id PK
        text aggregate_id
        text topic
        jsonb payload
        timestamptz published_at
    }
    IDEMPOTENCY_KEYS {
        uuid account_id PK
        text idempotency_key PK
        text request_hash
        text status
        jsonb response_body
    }
```

### Design decisions and their reasons

| Decision | Why | Trade-off / alternative |
|---|---|---|
| **`NUMERIC(19,4)` for money, `NUMERIC(20,8)` for quantities** | Exact decimal arithmetic. `double` cannot represent 0.1; rounding errors in a ledger are reconciliation incidents. Fractional shares need more decimals than cash. | Slower than integers. Alternative: `BIGINT` minor units (cents), fast and exact, but breaks for currencies/instruments needing more precision. Pick per column, document scale and rounding mode. |
| **`TIMESTAMPTZ` everywhere** | Stores an absolute instant (UTC internally). `TIMESTAMP` without zone is a wall-clock value whose meaning depends on whoever wrote it, a real problem for a multi-country broker. | Display/business dates (trade date, settlement date in the venue's zone) are separate `DATE` columns computed with an explicit zone. |
| **App-generated UUIDs** | Id known before insert (idempotency, outbox, events), no central sequence across services, safe to expose. | Random UUIDv4 scatters inserts across the B-tree (page splits, cache misses). Prefer **time-ordered UUIDv7** generated in the app (newer PostgreSQL versions add a native function; check Aurora version support). |
| **TEXT + CHECK for small state sets** (`status`, `side`) | Readable, easy to evolve in a migration (drop/add the CHECK), maps to `@Enumerated(STRING)`. | PostgreSQL `ENUM` types: compact and typed, adding a value is easy, removing/renaming is painful. Lookup tables: use when values carry attributes or are managed as data (`currencies` with minor units). |
| **Constraints in the DB** (CHECK, FK, UNIQUE, NOT NULL) | The database is the last line of defence; other writers (scripts, backfills, buggy services) exist. `CHECK (available >= 0)` makes an overdraft impossible, not just unlikely. | Slight write cost; FK checks take `KEY SHARE` locks on parents. Across services (separate DBs) there are no FKs: enforce by events/reconciliation. |
| **Double-entry ledger** (`journal_entries`, `postings`, `ledger_accounts`) | Every movement is balanced (sum of legs = 0 per currency, enforced at commit by a deferred constraint trigger), append-only (UPDATE/DELETE blocked), and fully auditable. Balances can always be recomputed. | More rows and writes. `cash_balances` is a **projection** kept in the same transaction for fast checks and reconciled nightly against the ledger (query 10 in `queries.sql`). |
| **Idempotency built into keys** | `UNIQUE (journal_type, reference_type, reference_id)`, `UNIQUE (exec_id, executed_at)` for fills, `UNIQUE (account_id, client_ref)` for orders, `idempotency_keys` table for the API. Retries and redelivered Kafka messages become no-ops. | Requires callers to send stable ids; key retention/expiry must be managed. |
| **Transactional outbox table** | State change and "event to publish" commit atomically; a relay publishes (polling with `SKIP LOCKED` or CDC). Fixes the dual-write problem DB + Kafka. | At-least-once delivery: consumers must dedupe. The table needs cleanup or partitioning. |
| **`trades` range-partitioned by month** | Append-only and huge; queries are time-bounded (partition pruning); retention = `DETACH`/`DROP PARTITION` (instant, no bloat), old partitions can be archived to S3. | Partition key must be in every PK/UNIQUE; partitions must be created ahead (pg_partman or a job); queries without the partition key scan all partitions. Partition when a table is large and has a time-based access/retention pattern, not by default. |
| **References by id across aggregates** | Keeps transactions small and services decoupled; JPA entities do not drag graphs. | Joins written explicitly in queries. |

### Idempotency-key flow for `POST /orders`

```mermaid
sequenceDiagram
    participant C as Client (app)
    participant O as order-service
    participant DB as Aurora (writer)
    C->>O: POST /orders, Idempotency-Key: k1
    O->>DB: INSERT idempotency_keys(k1, IN_PROGRESS) ON CONFLICT DO NOTHING
    alt inserted (first time)
        O->>DB: one transaction: insert order, reserve cash, outbox row
        O->>DB: UPDATE idempotency_keys SET COMPLETED, response
        O-->>C: 201 Created (orderId)
    else conflict, COMPLETED, same request_hash
        O-->>C: replay stored 201 response
    else conflict, IN_PROGRESS
        O-->>C: 409 Conflict (retry later)
    else conflict, different request_hash
        O-->>C: 422 key reused with a different body
    end
```

(The key row can also be written inside the business transaction itself; then a crash never
leaves an orphan `IN_PROGRESS` row, at the cost of holding the key's lock for the whole
transaction.)

---

## 4. Scaling a relational database (in this order)

1. **Make queries cheap**: right indexes, no N+1, keyset pagination, projections, set-based
   statements. Usually the biggest win by far.
2. **Scale up** the writer (bigger instance class) and right-size Serverless v2 ranges. Boring,
   fast, effective.
3. **Offload reads** to Aurora readers, with the read-your-writes rules below. Use a custom endpoint
   to isolate reporting from app reads.
4. **Cache** hot, slowly-changing reads (instrument reference data, FX rates for display) in
   process or in ElastiCache, with explicit TTL and invalidation.
5. **Move workloads out**: analytics to a warehouse/lake via CDC or zero-ETL integrations; event
   history to Kafka/S3; high-volume key-value access patterns to DynamoDB.
6. **Partition** big tables (time-based) for maintenance and pruning; it does not add write
   capacity by itself.
7. **Shard** (Limitless Database, or application-level sharding by `account_id`) as a **last
   resort**: every cross-shard query, transaction, migration and rebalancing becomes your problem.

### Read replicas and read-your-writes

Strategies, from simplest:

- **Return what you wrote**: the POST response contains the created order; the client shows it
  without reading back.
- **Route by consistency need, not by HTTP verb**: decision reads -> writer; dashboards ->
  readers. Make the choice visible in code (`@Transactional(readOnly = true)` means "may be stale"
  in our convention).
- **Session stickiness after a write**: for N seconds after a user writes, route that user's reads
  to the writer (a header or short-lived cookie set by the write).
- **Accept and show staleness** for history and charts ("updated a few seconds ago").

### Connection limits

`pods x pool size x services` must fit under the writer's `max_connections` at **maximum**
autoscaling, with headroom for failover reconnect storms. Lambda and bursty autoscaling are the
usual offenders: RDS Proxy, smaller pools, or fewer services sharing one cluster.

### SQL (Aurora) vs DynamoDB

| Question | Points to Aurora PostgreSQL | Points to DynamoDB |
|---|---|---|
| Access patterns | Unknown, evolving, ad-hoc queries, reporting, joins | Known up front, key-value / single-partition queries |
| Invariants | Multi-row, multi-table constraints (ledger balances, FKs, CHECKs) | Item-level conditions; small multi-item transactions |
| Consistency needs | Complex transactions across many rows | Single-item atomic conditional writes are enough |
| Scale profile | Up to a large single-writer capacity, read scaling via replicas | Very high, spiky throughput with predictable per-request latency, no connection management |
| Operations | Schema migrations, vacuum, connections, instance sizing | Capacity mode, partition key design, hot keys, GSIs |
| Serverless/Lambda fit | Needs RDS Proxy / Data API | Native (HTTP, IAM) |
| Multi-Region active-active | Global Database (single writer Region) or DSQL | Global tables |
| Acme examples | Orders, trades, positions, **cash ledger** (money invariants, reconciliation, reporting) | Idempotency keys at huge scale, session/device data, notification preferences, price snapshots cache, event-sourced timelines keyed by account |

Senior answer: *"Default to PostgreSQL for the system of record of money and orders, because the
invariants are relational and the queries will change. Use DynamoDB where the access pattern is
known, key-based and the scale or serverless fit justifies giving up joins and ad-hoc queries."*

---

## 5. Snippet tour (what to open and say)

- **Schema**: [`V1__core_schema.sql`](snippets/src/main/resources/db/migration/V1__core_schema.sql)
  - "money is NUMERIC, timestamps TIMESTAMPTZ, invariants are constraints, ledger is append-only
  and balanced at commit, trades are partitioned by month".
- **Safe migrations**: V2 (instant ADD COLUMN with `lock_timeout`), V3 (`CREATE INDEX CONCURRENTLY`,
  non-transactional), V4/V5 (expand/contract rename with sync trigger, `NOT VALID` + `VALIDATE`).
- **Atomic cash reservation**:
  [`CashReservationService.reserveForOrder`](snippets/src/main/java/com/acme/invest/portfolio/cash/CashReservationService.java)
  - idempotent journal insert, conditional UPDATE, ledger legs, outbox, one transaction.
  The race (lost update / overdraft) is written out in the class comment, and the integration
  test fires 10 concurrent 200 EUR reservations at 1,000 EUR and asserts exactly 5 succeed.
- **Outbox relay**: [`OutboxPoller`](snippets/src/main/java/com/acme/invest/outbox/OutboxPoller.java)
  - `FOR UPDATE SKIP LOCKED`, at-least-once, ordering caveats, batch cleanup.
- **Optimistic and pessimistic locks, keyset pagination**:
  [`OrderEntity`](snippets/src/main/java/com/acme/invest/order/domain/OrderEntity.java),
  [`OrderRepository`](snippets/src/main/java/com/acme/invest/order/persistence/OrderRepository.java).
- **Read/write routing**: [`DataSourceRoutingConfig`](snippets/src/main/java/com/acme/invest/config/DataSourceRoutingConfig.java).
- **Tests**: [`CashReservationServiceIT`](snippets/src/test/java/com/acme/invest/portfolio/cash/CashReservationServiceIT.java),
  [`OrderRepositoryIT`](snippets/src/test/java/com/acme/invest/order/persistence/OrderRepositoryIT.java)
  on a real PostgreSQL container.

---

## 6. Common mistakes / red flags

- `double`/`float` for money, or `BigDecimal.equals()` to compare amounts (`10.0` != `10.00`).
- `TIMESTAMP` without time zone, or business dates computed in the server's default zone.
- "Check then act" in Java (`if (balance >= amount) save(balance - amount)`) without a lock,
  conditional update or version check.
- Believing `@Transactional` alone prevents races. At READ COMMITTED it does not.
- Raising isolation to SERIALIZABLE without a retry loop.
- Holding a DB transaction (and its locks and connection) open across an HTTP call or a Kafka
  send to an external system.
- Publishing to Kafka inside the DB transaction and hoping both succeed (dual write). Use the outbox.
- Reading from a replica to make a money decision.
- `spring.jpa.open-in-view` left on; `FetchType.EAGER` as the fix for lazy loading; N+1 in list endpoints.
- `GenerationType.IDENTITY` plus expecting batch inserts.
- `@Transactional` on a private method or called via `this.`; checked exceptions that silently commit.
- `REQUIRES_NEW` inside hot paths with small pools (pool deadlock).
- Pools sized as "100 per pod, just in case" across 30 pods.
- `ddl-auto: update` in production; renaming a column in one migration; `CREATE INDEX` without
  `CONCURRENTLY` on a large live table; DDL without `lock_timeout`.
- `OFFSET` pagination on large, frequently-changing lists.
- Indexing every column; or an index whose column order does not match the query.
- Long-running transactions and idle-in-transaction sessions (vacuum cannot clean up: bloat).
- Advisory session locks behind RDS Proxy / transaction-pooling.
- Testing against H2 instead of real PostgreSQL.
- No restore drill; no failover drill; DNS cached forever in the JVM.
- Sharding before exhausting indexes, scale-up, replicas and caching.

---

## 7. Interview questions

**1. How is Aurora different from running PostgreSQL on RDS?**
Aurora replaces the per-instance disk with a shared, auto-growing storage volume replicated across
three AZs. The writer ships log records to storage; readers attach to the same volume, so up to 15
replicas with low lag, and failover promotes a reader instead of rebuilding. RDS PostgreSQL is
closer to community PostgreSQL, often cheaper for small workloads, with replicas that each keep a
full copy fed by WAL.

**2. What happens to my Spring service during an Aurora failover?**
In-flight transactions fail, connections drop, the cluster endpoint's DNS moves to the promoted
reader. The service must retry idempotent operations, not cache DNS for long, let Hikari evict and
recreate connections, and ideally use RDS Proxy or the AWS JDBC wrapper to shorten the impact.
We verify with failover drills, not assumptions.

**3. When would you use RDS Proxy?**
When the number of client connections is large or spiky relative to what the DB can hold:
Lambda, many small services, aggressive autoscaling. It pools and multiplexes, absorbs failover,
and enables IAM auth. Costs: an extra hop, pinning when sessions set state, and it keeps
Serverless v2 from pausing.

**4. Explain READ COMMITTED vs REPEATABLE READ in PostgreSQL with an example.**
READ COMMITTED takes a new snapshot per statement, so two reads in one transaction can differ, and
a read-modify-write in the app can lose updates. REPEATABLE READ keeps one snapshot for the whole
transaction and raises a serialization error if you try to update a row someone else changed
since your snapshot. It still allows write skew, e.g. two transactions each counting 2 open orders
and each inserting a third under a max-3 rule.

**5. Two BUY orders try to reserve the same cash at the same time. How do you make it safe?**
A single conditional `UPDATE ... SET available = available - x WHERE ... AND available >= x` and
check the row count. The second transaction blocks on the row lock and, under READ COMMITTED,
re-evaluates the WHERE on the committed row, so it updates zero rows. Plus `CHECK (available >= 0)`
as a safety net, and idempotency on the order id so retries do not double-reserve.

**6. Optimistic vs pessimistic locking: when each?**
Optimistic (`@Version`) when conflicts are rare or the edit spans user think-time (amend an order
from the app, version as ETag). Pessimistic (`FOR UPDATE`) when contention is high and the
critical section is short (fills and cancels on the same order). Best of all, an atomic
conditional statement when the rule fits in SQL.

**7. What is MVCC and what does it cost?**
Updates create new row versions; each transaction reads a snapshot, so readers and writers do not
block each other. Cost: dead tuples that VACUUM must clean, bloat when long transactions hold old
snapshots, and transaction-id wraparound maintenance.

**8. How do you avoid deadlocks?**
Acquire locks in a consistent order (sort ids, lock the parent first), keep transactions short with
no remote calls inside, prefer single set-based statements, and retry deadlock/serialization
errors at the transaction boundary for idempotent operations.

**9. How do you design the indexes for "orders of an account, newest first, paginated"?**
Composite `(account_id, created_at DESC, order_id DESC)`: equality first, then the sort keys,
with `order_id` as a tie-breaker. Keyset pagination with `(created_at, order_id) < (?, ?)` so each
page is a short index range scan with no sort, and the cost does not grow with page depth.

**10. Walk me through reading an EXPLAIN ANALYZE.**
Read inner nodes first. Compare estimated vs actual rows (big gaps mean bad statistics), multiply
per-loop numbers by loops, look at `Rows Removed by Filter` and Seq Scans on big tables, Sort
nodes that spill to disk, and BUFFERS to see how many pages were touched. Then fix the cause:
index, rewrite, statistics, or less data.

**11. How would you model the cash side of a broker?**
Double-entry ledger: journals with balanced, signed postings per currency, append-only, unique per
business event; a balances projection updated in the same transaction for fast checks; nightly
reconciliation of projection vs ledger, and of ledger vs bank/custodian statements. NUMERIC
everywhere, explicit rounding rules.

**12. How do you publish an event to Kafka reliably when an order is saved?**
Transactional outbox: write the event row in the same DB transaction as the order. A relay
(poller with `FOR UPDATE SKIP LOCKED`, or CDC with Debezium) publishes and marks it. Delivery is
at-least-once, so consumers are idempotent. Never "save then send" or "send then save".

**13. Your service has 20 pods with pools of 50. What could go wrong?**
1,000 connections to one writer, more at peak autoscaling, each a backend process. The DB spends
memory and CPU on connections instead of queries, may hit `max_connections`, and failover
reconnect storms get worse. Size from the DB budget down, start with small fixed pools, measure
pending-connection metrics, and add RDS Proxy if the arithmetic does not fit.

**14. Explain `@Transactional` pitfalls you have seen.**
Self-invocation bypasses the proxy; checked exceptions commit by default; `REQUIRES_NEW` takes a
second connection and can deadlock the pool; `readOnly` routed to a replica breaks
read-your-writes; transactions held open across remote calls; open-in-view keeping sessions alive
during serialisation.

**15. How do you rename a column with zero downtime?**
Expand/contract: add the new column, keep both in sync (dual write or trigger), backfill in
batches, switch reads and writes to the new column in the next release, then validate constraints
and drop the old column in a later release. Each step is compatible with the app versions running
during the rolling deploy, and DDL runs with a short `lock_timeout`.

**16. When would you choose DynamoDB over Aurora at Acme?**
For known key-based access patterns with very high or spiky scale and no relational invariants:
idempotency keys at massive scale, device/session data, notification preferences, per-account
timelines. The money ledger, orders and positions stay in PostgreSQL because their invariants and
queries are relational.

**17. What are Aurora DSQL and Limitless Database, and would you use them?**
DSQL is a serverless, distributed, PostgreSQL-compatible database with active-active multi-Region
and optimistic concurrency (retries mandatory, several PostgreSQL features unsupported, e.g.
PL/pgSQL and temporary tables). Limitless shards Aurora PostgreSQL behind routers with sharded,
reference and standard tables. I would consider them only when a single writer is truly the
bottleneck or multi-Region active-active is a hard requirement, and after checking the current
compatibility limits against our schema.

**18. How do you test database code?**
Testcontainers with the same PostgreSQL major version as production, real Flyway migrations,
tests for constraints, concurrency (parallel reservations), idempotency and locking behaviour,
plus a smoke stage on a real Aurora environment. No H2: it does not behave like PostgreSQL in
exactly the areas that matter.

**19. What is the difference between backups and PITR on Aurora, and how do you recover from a bad deploy that corrupted data?**
Automated backups are continuous within a 1-35 day retention and allow restore to a point in time
into a **new** cluster; snapshots are manual and kept until deleted. For a bad deploy I would
restore to just before it into a new cluster, then repair the affected rows in production from it
with a reviewed script, rather than swapping the whole database and losing everything written since.

---

## 8. Explain it in 60 seconds

"Acme's system of record for orders, trades, positions and cash is Aurora PostgreSQL. Aurora gives
us one writer and up to fifteen readers on a shared, three-AZ storage volume, so failover promotes
a reader quickly and replicas have low but non-zero lag; anything that decides about money reads
from the writer. Money is NUMERIC in a double-entry ledger whose invariants the database enforces:
balanced journals, no negative balances, append-only postings. Concurrency is handled explicitly:
cash is reserved with a single conditional UPDATE, so two simultaneous orders cannot overdraw;
orders use @Version for user edits and FOR UPDATE for hot paths; and events leave through a
transactional outbox drained with SKIP LOCKED. Indexes are designed from queries and proven with
EXPLAIN, and pagination is keyset. In Spring, open-in-view is off, pools are small and sized from
the database's connection budget, Lambdas go through RDS Proxy, and migrations follow
expand/contract so rolling deploys never break. Sharding with Limitless or moving to DSQL is the
last step, not the first."
