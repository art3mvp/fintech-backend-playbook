# 04 · DynamoDB and NoSQL data modelling

## What you must be able to say

1. In DynamoDB you design the keys from the access patterns. The partition key spreads data and load, the sort key orders items within a partition, and every read must be a GetItem or a Query on a key. A Scan means the model is wrong.
2. Single-table design stores items that are read together under one partition key, so one Query returns the pre-joined set. Overloaded and sparse GSIs serve the other access patterns. You pay at write time so reads stay cheap and predictable.
3. Correctness comes from condition expressions: `attribute_not_exists` for idempotent creates, a `version` condition for optimistic locking, and `TransactWriteItems` for all-or-nothing changes to up to 100 items, each item costing double.
4. Capacity is per partition (about 3,000 RCU and 1,000 WCU for one key). Hot keys, filter expressions, Scans, large items and GSI write amplification are where both cost and throttling come from.
5. Streams plus Lambda give change data capture: an atomic write becomes an event with no dual write. I would still keep a ledger, reporting and ad-hoc queries on Aurora.

---

## Contents

1. [The NoSQL landscape in one page](#1-the-nosql-landscape-in-one-page)
2. [CAP, PACELC and where DynamoDB sits](#2-cap-pacelc-and-where-dynamodb-sits)
3. [When NoSQL is the wrong choice](#3-when-nosql-is-the-wrong-choice)
4. [DynamoDB core](#4-dynamodb-core)
5. [Modelling: access patterns first, single-table design](#5-modelling-access-patterns-first-single-table-design)
6. [Writes: conditions, locking, counters, transactions, batches, TTL, hot keys](#6-writes)
7. [Streams + Lambda: CDC, outbox alternative, read models](#7-dynamodb-streams--lambda)
8. [Global tables, DAX, backups, encryption, IAM, cost](#8-operating-it-global-tables-dax-backups-encryption-iam-cost)
9. [DynamoDB vs Aurora vs MongoDB vs Cassandra for a broker](#9-decision-guide-for-a-broker)
10. [Java: Enhanced Client, the snippets, local testing](#10-java-enhanced-client-snippets-and-local-testing)
11. [Common mistakes / red flags](#11-common-mistakes--red-flags)
12. [Interview questions](#12-interview-questions)
13. [Explain it in 60 seconds](#13-explain-it-in-60-seconds)

Worked example (read alongside §5): **[data-model-acme-invest.md](data-model-acme-invest.md)**.

---

## 1. The NoSQL landscape in one page

"NoSQL" groups four quite different data models. What they share is that each gives up something
relational databases offer (joins, ad-hoc queries, multi-row transactions, a fixed schema) to get
something in return: horizontal scale, predictable latency, schema flexibility, or a better fit
for a particular shape of data.

| Model | Unit of data | You query by | Typical products | Good at | Weak at |
|---|---|---|---|---|---|
| Key-value | opaque value under a key | the key only | Redis, Memcached, DynamoDB (at its simplest) | sessions, caches, idempotency keys, rate limits | anything beyond lookup by key |
| Document | JSON-like document | key, plus secondary indexes on fields, plus an aggregation language | MongoDB, Couchbase, Amazon DocumentDB | aggregates read and written whole (an order with its lines), evolving schemas | cross-document joins and invariants (mitigated by multi-document transactions, at a cost) |
| Wide-column / partitioned row store | rows grouped in a partition, sorted by clustering key | partition key + range on the clustering key | Cassandra, ScyllaDB, Amazon Keyspaces, HBase, Bigtable, DynamoDB | very high write throughput, time series, append-heavy data | ad-hoc queries; everything has to be modelled per query |
| Graph | nodes + edges with properties | traversals (Cypher, Gremlin, SPARQL) | Neo4j, Amazon Neptune | relationship-heavy questions: fraud rings, beneficial ownership, KYC networks | high-volume simple OLTP, aggregations over everything |

**Where DynamoDB fits:** a managed key-value store with a wide-column flavour. Items are
schemaless maps, addressed by a partition key and an optional sort key. Within one partition key,
items are sorted, so you can range-query them. In practice it behaves like a single huge, fully
managed, partitioned row store where you choose the partitioning yourself.

**Interview trap: Dynamo is not DynamoDB.** The 2007 *Dynamo* paper described a leaderless store with
sloppy quorums, hinted handoff and vector clocks, where the application had to reconcile conflicts.
*DynamoDB* (2012) took the lessons but not that design. Each partition is replicated across three
Availability Zones with a **leader** (Multi-Paxos, per the 2022 USENIX ATC paper). Writes go through
the leader. Strongly consistent reads are served by the leader. There are no client-side conflict
merges inside one Region.

---

## 2. CAP, PACELC and where DynamoDB sits

**CAP:** if the network partitions (P), a distributed store must choose between consistency (C:
every read sees the latest write or fails) and availability (A: every request gets a non-error
answer). CAP only describes behaviour *during* a partition, and it is binary, which makes it a blunt tool.

**PACELC** adds the everyday trade-off: *if Partition, choose A or C; Else (normal operation),
choose Latency or Consistency.* For system design this is the more useful lens, because partitions are
rare and latency is constant.

| System / mode | During a partition | Normal operation | Why |
|---|---|---|---|
| DynamoDB, single Region, strongly consistent read | C (a replica that cannot reach the leader cannot serve it) | EC: pays latency, served by the leader | read must reflect all acknowledged writes |
| DynamoDB, single Region, eventually consistent read (default) | A (any replica answers) | EL: lower latency and half the RCU, may be slightly stale | |
| DynamoDB global table, MREC (multi-Region eventual) | A: every Region accepts writes | EL: async replication, typically under a second; last writer wins | |
| DynamoDB global table, MRSC (multi-Region strong) | C: writes need another Region to acknowledge | EC: higher write latency, RPO 0 | synchronous replication across 3 Regions |
| Aurora PostgreSQL (single writer) | C | EC on the writer, EL on replicas (replica lag) | |
| Cassandra | tunable per query (`ONE` ... `QUORUM` ... `ALL`) | tunable | consistency level per request |

The key sentence: **DynamoDB lets you choose consistency per request, within a Region.**
`ConsistentRead=true` on GetItem/Query/Scan against the table or an LSI. GSIs are **always**
eventually consistent. So any read-modify-write must read from the table, not from a GSI.

---

## 3. When NoSQL is the wrong choice

Be ready to argue *against* DynamoDB. A senior answer names the situations where it hurts:

- **Access patterns are unknown or keep changing.** Early product discovery, an admin back-office, "let the
  analysts query it". In DynamoDB every new query shape is a new index or a data migration.
- **Ad-hoc, analytical or reporting queries.** Aggregations, GROUP BY, joins across entities, "top N by X".
  Export to S3 or stream to a warehouse instead.
- **Invariants span many rows.** A double-entry ledger where postings must balance, reconciliation
  against custodians, "sum of client money equals the safeguarding account". Possible with transactions
  of up to 100 items, but SQL constraints, serializable transactions and SQL reconciliation are much easier
  to prove to an auditor.
- **Rich many-to-many relationships queried from many sides.** Each side needs its own index, and
  updates fan out.
- **The data is small and the team is relational.** A few GB with moderate traffic fits comfortably in
  Aurora or RDS. DynamoDB's operational advantages matter less than its modelling cost.
- **You need strong consistency from secondary indexes.** GSIs are eventually consistent, full stop.
- **Large blobs.** Items are capped at 400 KB. Store documents and statements in S3 and keep a pointer.

---

## 4. DynamoDB core

### 4.1 Tables, items, attributes, keys

- **Table**: a collection of items. No schema except the key attributes (and any index key attributes).
- **Item**: a map of attributes, **max 400 KB** including attribute *names*. Long attribute names cost
  storage and capacity on every item.
- **Types**: scalars `S`, `N` (decimal, up to 38 digits of precision, sent as a string, which is why it is
  safe for `BigDecimal` money), `B`, `BOOL`, `NULL`; documents `M` (map) and `L` (list), nested up to 32
  levels; sets `SS`, `NS`, `BS`.
- **Primary key**, one of:
  - *simple*: partition key only (1 to 2048 bytes) → GetItem only, one item per key;
  - *composite*: partition key + sort key (1 to 1024 bytes) → many items per partition key, sorted by
    the sort key, range-queryable. All items sharing a partition key form an **item collection**.

### 4.2 How partitioning works

```mermaid
flowchart LR
    C["Client request<br/>PK = ACCT#A123"] --> R[Request router]
    R -->|"hash(PK) → key range"| P2
    subgraph Storage
        P1["Partition 1<br/>hash range 00-3F<br/>3 replicas in 3 AZs"]
        P2["Partition 2<br/>hash range 40-7F<br/>leader + 2 followers"]
        P3["Partition 3<br/>hash range 80-FF"]
    end
    P2 -->|"items of ACCT#A123<br/>sorted by SK"| SK["PROFILE<br/>CASH#EUR<br/>POS#..."]
```

- DynamoDB hashes the **partition key** to pick a partition. Within a partition, the item collection is
  stored sorted by **sort key**. That is why `Query` needs an equality condition on the partition key
  and can only use range conditions on the sort key.
- Partitions split automatically on size and on throughput. You do not manage them, but you must
  **design for them**. A single partition key value can be served at up to about **3,000 RCU and
  1,000 WCU per second**. No table-level setting changes that.
- **Burst capacity**: unused capacity from about the last 5 minutes can absorb short spikes. AWS
  documents this as subject to change, so do not design around it.
- **Adaptive capacity** shifts throughput to hot partitions automatically and can isolate a very hot item
  on its own partition ("split for heat"). It cannot split one item collection in two if traffic follows
  a monotonically increasing sort key, nor when the table has an LSI. It also cannot make one key exceed
  the per-key ceiling.

Consequence: **high-cardinality, evenly accessed partition keys** (accountId, orderId) are good. Low
cardinality or skewed keys (status, date, country, "the popular instrument") create hot partitions.

### 4.3 Capacity units: the arithmetic you must do on a whiteboard

| Unit | Definition |
|---|---|
| 1 RCU | one strongly consistent read per second of an item up to 4 KB; or two eventually consistent reads; transactional reads cost 2x |
| 1 WCU | one write per second of an item up to 1 KB; transactional writes cost 2x |
| On-demand | billed per read request unit / write request unit, same size rules |

Rounding is per item for GetItem/PutItem, but **per total size read** for Query/Scan:

| Operation | Size | Cost |
|---|---|---|
| GetItem, strongly consistent | 6 KB | ceil(6/4) = 2 RCU |
| GetItem, eventually consistent | 6 KB | 1 RCU |
| PutItem | 2.5 KB | ceil(2.5/1) = 3 WCU |
| Same PutItem inside TransactWriteItems | 2.5 KB | 6 WCU (prepare + commit) |
| Query returning 50 items × 300 B (15 KB), eventually consistent | 15 KB | ceil(15/4)/2 = 2 RCU, vs 25 RCU for 50 GetItems |
| UpdateItem changing 1 attribute of a 3 KB item | 3 KB | **3 WCU**: an update costs the size of the larger of the before and after item, not of the change |

**GSI write amplification.** Every base-table write that touches attributes projected into a GSI also
writes the GSI, with its own capacity. Changing a GSI key value is a **delete + insert** in that index.
Placing one Acme order (1 KB) writes the base table + GSI1 + GSI2 + GSI3, about 4 WCU before
transaction doubling. That is fine, but count it.

### 4.4 Capacity modes

| | On-demand | Provisioned (+ auto scaling) |
|---|---|---|
| You set | nothing (optionally a **max** read/write throughput per table and per GSI as a cost guard) | RCU/WCU per table and per GSI, with auto scaling min/max/target utilisation |
| Scaling | instant up to **2x the previous peak**; beyond that, growth spread over about 30 minutes or you throttle. New on-demand tables start able to sustain about 4,000 writes/s and 12,000 reads/s | Application Auto Scaling target tracking reacts in minutes; scheduled scaling for known peaks |
| Pre-warming | **warm throughput**: declare reads/writes per second a table or GSI must handle instantly (e.g. before a product launch) | provision ahead |
| Best for | spiky or unknown traffic, new services, dev/test, many small tables | steady, predictable load with high utilisation; reserved capacity discounts |
| Pricing | per request; AWS cut on-demand prices by 50% in November 2024, which moved the break-even point towards on-demand | per provisioned hour whether used or not |
| Switching | provisioned → on-demand up to 4 times per 24 h; on-demand → provisioned any time | |

A broker's load is **predictable but spiky**: market open, market close, news, payday investing. Two
good answers: on-demand with warm throughput and max-throughput guards (simple), or provisioned with
scheduled scaling ahead of market open plus target tracking (cheaper at steady high utilisation).
Also consider the **Standard-IA table class** for large, rarely read tables (old trade history): cheaper
storage, more expensive requests.

Default quotas you should know exist (they are adjustable, check current values): 40,000 RCU/WCU per
table, 20 GSIs per table, 5 LSIs per table (fixed), 2,500 tables per Region per account.

### 4.5 Read consistency

- **Eventually consistent** (default): may miss a write acknowledged a moment ago. Half the cost.
- **Strongly consistent**: reflects all writes acknowledged before the read. Table and LSI only, not on
  GSIs, not across Regions in MREC global tables. Use it for read-modify-write and for "show me my balance
  right after the trade".
- **Transactional reads** (`TransactGetItems`, up to 100 items): a serializable snapshot across items, at 2x cost.

### 4.6 GetItem, BatchGetItem, Query, Scan

| API | What it does | Limits | Use for |
|---|---|---|---|
| `GetItem` | one item by full primary key | 1 item | by-id lookups |
| `BatchGetItem` | up to **100** items by full key, across tables, in parallel | 16 MB per response; may return `UnprocessedKeys`, which you must retry | hydrating a known list of ids; not atomic, not ordered |
| `Query` | items of **one** partition key, optional sort-key condition (`=`, `<`, `<=`, `>`, `>=`, `BETWEEN`, `begins_with`), ascending or descending | 1 MB of data **read** per call, then `LastEvaluatedKey` | everything else; the workhorse |
| `Scan` | reads the whole table or index, optional parallel segments | 1 MB per call | backfills, migrations, small admin tables; **never** on a request path |

### 4.7 Pagination

- Each Query/Scan call reads **at most 1 MB** (before any filter) or `Limit` items, whichever comes first.
- If more data may remain, the response has `LastEvaluatedKey`. Pass it as `ExclusiveStartKey` in
  the next call. **No `LastEvaluatedKey` = done.** A page with zero items and a `LastEvaluatedKey` is
  normal (filters, or a page boundary). Keep paging.
- `Limit` is the number of items **evaluated**, not returned. With a filter, `Limit=10` may return 0 items.
- There is no offset/page-number pagination and no cheap total count. Design APIs with cursors.
- Do not expose `LastEvaluatedKey` raw. It leaks your key design and lets a client tamper with the start
  key. [`PageCursor`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/PageCursor.java)
  signs it with HMAC and checks that it belongs to the caller's partition.

### 4.8 The filter expression cost trap

A `FilterExpression` is applied **after** items are read and **after** the 1 MB page limit. You pay
for everything read, and the 1 MB budget is spent before filtering.

Example: account A123 has 4,000 historical orders of about 1 KB. "Open orders" as
`Query GSI1 PK=ACCT#A123 FILTER status IN (open statuses)`:

- reads about 4 MB → at least 4 sequential pages → about 512 RCU (4,096 KB / 4 KB = 1,024 units, halved because GSI reads are always eventually consistent);
- returns maybe 3 items, with several **empty pages** in between;
- latency = 4 sequential round trips.

The sparse GSI2 reads only the 3 open orders: 1 page, about 1 RCU. **Rule: filters are for trimming
a few percent of a result, never for selecting it.** Selection belongs in the key condition.

---

## 5. Modelling: access patterns first, single-table design

### 5.1 The process

1. **Entities and relationships**: draw the ER diagram anyway. You still need to understand the domain.
2. **List every access pattern** with its parameters, frequency, latency need and consistency need
   ("orders of an account, newest first, by date range, paginated, eventual OK").
3. **Design the primary key** for the hottest, most consistency-sensitive patterns.
4. **Add GSIs** for the remaining patterns. Overload them so one index serves several entity types.
5. **Check write paths**: which items change together (transactions), what makes each write idempotent,
   where hot keys could appear.
6. **Walk every access pattern** against the design. Each must be one GetItem/Query (or a small
   bounded fan-out). Any Scan means go back to step 3.
7. **Document the key grammar in code**, in one place ([`Keys.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/Keys.java)).

The full Acme Invest worked example (17 access patterns, item layout, index table, design
reasoning, a Mermaid diagram of the key design) is in **[data-model-acme-invest.md](data-model-acme-invest.md)**.
Summary:

| Item | PK | SK | GSI1 | GSI2 (sparse) | GSI3 (sparse, sharded) |
|---|---|---|---|---|---|
| Account | `ACCT#a` | `PROFILE` | | | |
| Buying power | `ACCT#a` | `CASH#EUR` | | | |
| Position | `ACCT#a` | `POS#isin` | `INSTR#isin` / `ACCT#a` | | |
| Order | `ORDER#o` | `ORDER` | `ACCT#a` / `ORDER#ts#o` | `ACCT#a` / `OPEN#ts#o` while open | `OPEN#day#n` / `o` while open |
| Trade | `ORDER#o` | `TRADE#ts#t` | `ACCT#a` / `TRADE#ts#t` | | |
| Idempotency | `IDEMP#a#key` | `IDEMP` (TTL) | | | |

### 5.2 Techniques, named

- **Item collection / pre-joined data**: profile, cash and positions share `ACCT#a`, so the account overview is one
  Query ([`AccountOverviewReader`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/AccountOverviewReader.java)).
  The join happens at write time, when you choose the key.
- **Adjacency list**: a parent and its children share the parent's partition key (`ORDER#o` with
  `ORDER` and `TRADE#...` sort keys). One-to-many in one Query. For many-to-many, write an edge item on
  each side, or one edge item plus an inverted GSI (swap PK and SK in the index).
- **Composite sort key**: `ORDER#<ts>#<orderId>` encodes type + time + tiebreaker. Enables `begins_with`
  for the type, `BETWEEN` for time ranges, and descending order. Hierarchies work the same way:
  `COUNTRY#ES#CITY#MAD#...` lets `begins_with` query at any level.
- **GSI overloading**: generic attribute names (`GSI1PK`, `GSI1SK`) carry different meanings per
  entity type. One index serves "orders by account", "trades by account" and "holders by instrument". You
  save index count (20 per table by default) and write cost. You lose self-describing names.
- **Sparse index**: only items that have the index key attributes appear in the index. Setting or removing
  the attribute moves an item in or out. Ideal for "open", "flagged", "pending review" subsets.
- **Inverted index**: a GSI with PK and SK swapped, so many-to-many edges can be read from both sides.
- **Write sharding**: append `#0..N-1` to a hot partition key and fan out reads (§6.7).
- **Multi-attribute GSI keys** (added November 2025): a GSI partition key and sort key can each be made
  of **up to 4 existing attributes**, instead of a concatenated string attribute you maintain yourself.
  Queries must give equality on all partition-key attributes and go left-to-right on sort-key attributes,
  with any range condition last. This removes much of the "synthetic key attribute" boilerplate on new
  tables. Check current support in your IaC provider (Terraform's `key_schema` block), in DynamoDB Local
  and in the Enhanced Client before relying on it.

### 5.3 LSI vs GSI

| | LSI | GSI |
|---|---|---|
| Partition key | same as table | any attribute(s) |
| Created | only at table creation | any time (backfill runs online) |
| Consistency | strong or eventual | eventual only |
| Capacity | shares the table's | its own (and can throttle base-table writes if under-provisioned) |
| Limits | 5 per table; **10 GB per item collection**; blocks split-for-heat of item collections | 20 per table by default |
| Use when | you need strongly consistent reads with an alternative sort order *within* a partition, and item collections stay small | almost always |

### 5.4 Single-table vs multi-table

| Single table (per service) | One table per entity |
|---|---|
| Related items fetched together in one Query (fewer round trips, lower latency) | Simpler to read, explain and operate; obvious IAM and metrics per entity |
| One stream for all of the service's changes (one CDC pipeline) | Per-entity streams, TTL, backups, capacity modes, table classes |
| Fewer GSIs overall thanks to overloading | Entities with very different access/retention profiles do not interfere |
| Harder: generic attribute names, key grammar discipline, mixed-type queries, harder to evolve, analytics exports need a mapping layer | Multiple round trips (or BatchGetItem) when entities are read together |

**My position:** single-table *per bounded context* when the service has entities that are read together on hot
paths (order + trades, account + cash + positions). Separate tables for data with a different
lifecycle or owner (audit logs, large append-only history with different retention or table class).
Never one table shared by several services: that is a shared database with extra steps.

---

## 6. Writes

### 6.1 Condition expressions

Every write (`PutItem`, `UpdateItem`, `DeleteItem`, and each action in a transaction) can carry a
`ConditionExpression`, evaluated atomically against the **current version of that same item**. If
it is false, the write fails with `ConditionalCheckFailedException` and consumes write capacity anyway.
Ask for `ReturnValuesOnConditionCheckFailure=ALL_OLD` to get the current item back without a second read.

Functions and operators: `attribute_exists`, `attribute_not_exists`, `attribute_type`,
`begins_with`, `contains`, `size`, comparisons, `BETWEEN`, `IN`, `AND/OR/NOT`. **No arithmetic** in
conditions, so store any value you need to compare against (e.g. `available`, `availableQuantity`).
Use `ExpressionAttributeNames` (`#status`) for reserved words. `status` and `type` are both reserved.

### 6.2 Idempotent create: `attribute_not_exists`

```text
PutItem ORDER#o / ORDER   ConditionExpression: attribute_not_exists(PK)
```

"Put only if no item with this primary key exists." `attribute_not_exists(PK)` checks the item with
this exact PK+SK, not "any item in the partition". Without the condition, `PutItem` silently
**replaces** an existing item: a retried create would overwrite later state changes.
See `OrderRepository.createIfAbsent` and the IDEMP item in `OrderPlacementWriter`.

**Idempotency for client retries** (`POST /orders` with an `Idempotency-Key` header):
store `IDEMP#account#key → {orderId, requestHash}` with `attribute_not_exists`, in the **same
transaction** as the order. On conflict, return the original orderId if the request hash matches. If it does not, reject it
(same key, different payload = client bug). A TTL attribute cleans up the keys.

### 6.3 Optimistic locking: version attribute

```text
read item (version = 7) → apply business rule → UpdateItem ... SET version = 8 CONDITION version = 7
```

If someone else wrote in between, the condition fails. Re-read, re-apply the rule, and retry a bounded number of times.
The Enhanced Client does this automatically with `@DynamoDbVersionAttribute` (the
`VersionedRecordExtension` is loaded by default). See `OrderRepository.transition`. Two notes:

- the version check only protects writes that **include** it: a low-level update that forgets
  `version = version + 1` breaks the lock for everyone. In `cancel`, the low-level path increments it too;
- alternatively, put the business rule in the condition itself (`status IN (:allowedFrom)`), with no read
  needed. Prefer that when the rule fits in a condition.

### 6.4 Atomic counters

`UpdateItem ... ADD filledQuantity :q` or `SET n = n + :q` is atomic: no lost updates under concurrency,
no read needed. But it is **not idempotent**: a retried `ADD` counts twice. In a broker that is a
position or cash error. Make it safe by pairing it, in one transaction, with a conditional insert of
a deterministic dedupe item (the trade item in `FillWriter`), or by conditioning on a last-applied sequence
(`lastLedgerSeq < :seq`).

### 6.5 TransactWriteItems

- Up to **100 actions** (`Put`, `Update`, `Delete`, `ConditionCheck`) on distinct items, across tables
  in the same account and Region, **4 MB** total. You cannot target the same item twice in one transaction.
- All-or-nothing, serializable with respect to single-item writes and GetItem. Queries/Scans see
  read-committed data, not a half-applied transaction.
- **Cost: 2x** (prepare + commit) per item, charged **even when the transaction is cancelled**.
- Failure is a `TransactionCanceledException` with `CancellationReasons` **in the same order as the
  actions**: `ConditionalCheckFailed`, `TransactionConflict` (another transaction on the same item),
  `ValidationError`, throttling... The SDK does **not** retry a cancelled transaction. That is your decision.
- `ClientRequestToken` makes the call idempotent for **10 minutes**. Reusing a token with different
  parameters gives `IdempotentParameterMismatchException`. It protects SDK/network retries of the *same*
  call. Business idempotency (a client retrying a day later) still needs the IDEMP item.
- Transactions are Region-local. In a global table, other Regions may briefly see partial results, and
  MRSC global tables do not support transactions at all.
- Not a substitute for a relational database: contention on hot items (`TransactionConflict`), the item cap,
  and no cross-service transactions. Across services use events and sagas.

Acme example ([`OrderPlacementWriter`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/OrderPlacementWriter.java)):

```mermaid
sequenceDiagram
    participant API as order-service API
    participant DDB as DynamoDB
    API->>DDB: TransactWriteItems [0] Put IDEMP (attribute_not_exists)<br/>[1] Update CASH (available >= amt)<br/>[2] Put ORDER (attribute_not_exists)
    alt all conditions true
        DDB-->>API: OK (6 WCU for three items up to 1 KB each)
        API-->>API: 201 Created
    else reason[0] ConditionalCheckFailed
        DDB-->>API: Cancelled + old IDEMP item
        API-->>API: same hash → 200 with original orderId, else 422
    else reason[1] ConditionalCheckFailed
        DDB-->>API: Cancelled
        API-->>API: 422 insufficient buying power
    else TransactionConflict / throttling
        DDB-->>API: Cancelled
        API-->>API: retry with backoff (safe: idempotent by construction)
    end
```

### 6.6 Batch writes and unprocessed items

`BatchWriteItem`: up to **25** puts/deletes, **16 MB**, across tables. **Not atomic, no conditions, no
updates.** The call can return `200 OK` with `UnprocessedItems` (usually throttling). If you ignore them,
you silently lose writes. Retry them with exponential backoff and jitter
(`PositionRepository.backfill`). Use batches for loads, backfills and migrations, never for business
writes that need invariants. `BatchGetItem` has the same shape: `UnprocessedKeys`.

### 6.7 TTL

- Set a **Number attribute holding epoch seconds**. DynamoDB deletes the item *some time after* it
  expires, **typically within a few days**, not at the second.
- Expired items can still be returned until deleted, so filter them (`expiresAt > :now`) if it matters.
- TTL deletes consume **no WCU** in the Region where they happen (replicated deletes in global tables
  are billed). They appear in the stream as **service** deletions, which lets you archive them or ignore them.
- Good for: idempotency keys, sessions, quotes cache, notification inbox. **Never** for orders, trades
  or anything under record-keeping rules. Archive those to S3 instead.
- Enabling/disabling TTL is limited to one change per hour per table.

### 6.8 Hot partitions and write sharding

Symptoms: `ThrottlingException` / `ProvisionedThroughputExceededException` while the table's total consumed capacity is far
below what is provisioned. Find the key with **CloudWatch Contributor Insights** (top keys by traffic and by
throttles).

Typical broker hot keys and fixes:

| Hot key | Fix |
|---|---|
| "all open orders today" in one GSI partition | write sharding `OPEN#date#0..15` (GSI3) and fan-out reads |
| a global sequence/counter item | do not have one; use UUIDs / ULIDs, or shard the counter and sum on read |
| the latest quote of a popular instrument read by everyone | cache in-process or in ElastiCache; DynamoDB is not a fan-out cache |
| one omnibus/institutional account with huge activity | shard its timeline key by time bucket (`ACCT#a#2026-12`) |
| time-based partition key (`DATE#2026-12-08`) | never use time as the partition key for writes; put time in the sort key |

Write sharding: pick N from the expected peak writes/second divided by a comfortable per-partition budget. Derive
the suffix from a stable attribute (hash of orderId) when you must update or delete the item later.
Random suffixes are fine for append-only data that you only read back by fanning out.

---

## 7. DynamoDB Streams + Lambda

### 7.1 What a stream is

- An ordered log of item-level changes (`INSERT`, `MODIFY`, `REMOVE`), kept **24 hours**.
- **Ordering is per item** (per primary key), not across items or partitions.
- Each change appears **exactly once in the stream**. Your consumer still sees it **at least once**,
  because of retries.
- `StreamViewType`: `KEYS_ONLY`, `NEW_IMAGE`, `OLD_IMAGE`, `NEW_AND_OLD_IMAGES`. It cannot be changed
  later without re-creating the stream. Take `NEW_AND_OLD_IMAGES` if you need to diff (status transitions).
- At most **2 concurrent readers per shard** (1 recommended for global tables). Lambda event source
  mappings count as readers. For more consumers, fan out downstream (Kafka, EventBridge, SNS), or use
  Kinesis Data Streams for DynamoDB (longer retention, more consumers, at extra cost).

### 7.2 CDC as an outbox alternative

The dual-write problem: "update the database **and** publish to Kafka" cannot be atomic across two
systems. The classic fix is a transactional outbox table plus a relay. With DynamoDB:

```mermaid
flowchart LR
    API[order-service] -->|"TransactWriteItems<br/>(order + cash + idempotency)"| T[(acme-trading)]
    T -->|"Stream: NEW_AND_OLD_IMAGES<br/>ordered per item, 24h"| ESM["Lambda event source mapping<br/>filter entityType=ORDER<br/>partial batch response<br/>bisect + retries + on-failure SQS"]
    ESM --> L[OrderStreamHandler]
    L -->|"key = orderId<br/>eventId = orderId:version"| K[(Kafka orders.v1)]
    K --> P[portfolio-service]
    K --> N[notification-service]
    K --> R[read models / analytics]
    ESM -.->|"failed batch metadata"| DLQ[(SQS on-failure)]
```

- The committed write **is** the event source, so no outbox table is needed and there is no dual write.
- If you need an event that is not just "item changed" (e.g. a domain event with intent, like
  `OrderRejectedByRisk` with a reason), either derive it from old/new images or write an explicit
  **event item** in the same transaction (an outbox item with TTL) and publish that. This is the
  in-table outbox, and it keeps a stable public contract that does not mirror your storage schema.
- Do not publish the raw item. Map it to a versioned public event
  ([`OrderStreamHandler`](snippets/order-stream-lambda/src/main/java/com/acme/invest/order/stream/OrderStreamHandler.java)
  emits `OrderStatusChanged` with `eventId = orderId:version` for consumer deduplication).

### 7.3 Failure handling (the part interviewers probe)

- By default a failing batch is retried **until the records expire (24 h)**, blocking the shard. Bound it:
  `maximum_retry_attempts`, `maximum_record_age_in_seconds`, `bisect_batch_on_function_error`, an
  **on-failure destination** (SQS/SNS). That destination receives metadata (shard, sequence range), not the data, so
  replay by re-reading items.
- Use **`ReportBatchItemFailures`**: return the sequence number of the **first** failed record. Lambda
  checkpoints before it and retries from there, which keeps per-item order.
- **Event filtering** at the event source mapping drops irrelevant records (IDEMP items, TTL deletes)
  before invocation.
- Alarm on **`IteratorAge`**. If the consumer falls 24 h behind, changes are lost for good.
- Consumers must be **idempotent** (dedupe on `eventId`, or upsert by version).

### 7.4 Building read models

Same pipeline, different sink: aggregate per-account statistics into another DynamoDB item,
index orders into OpenSearch for free-text search by support, or land changes in S3 for Athena.
Ad-hoc analytics without touching the live table: **export to S3** (point-in-time export, no RCU used)
or zero-ETL integrations into analytics stores. Check what is available in your Region.

---

## 8. Operating it: global tables, DAX, backups, encryption, IAM, cost

### 8.1 Global tables

Multi-Region, multi-active replicas of one table. Two consistency modes, chosen at creation and fixed:

| | MREC (default) | MRSC |
|---|---|---|
| Replication | async, typically under a second | sync to at least one other Region before success |
| Conflicts | **last writer wins** per item (by internal timestamp) | concurrent writes to the same item in two Regions: one fails with `ReplicatedWriteConflictException` (retryable) |
| Strong reads | only reflect writes made in the same Region | latest version in any Region |
| Conditional writes | evaluated against the local Region's version | against the latest version |
| Transactions | atomic only in the invoking Region | not supported |
| RPO | seconds (replication lag) | zero |
| Topology | any number of Regions | exactly 3 Regions (3 replicas, or 2 replicas + 1 witness) |
| Other | TTL supported, streams always on | no TTL, no LSIs, GSIs eventually consistent; create from an empty table |

For a broker: **last-writer-wins is unacceptable for balances and order state** if two Regions can
write the same item. With MREC, the standard pattern is **single-writer-per-item**: route each account to a
"home" Region and write only there, with failover as an explicit operation. Other Regions are for reads and DR.
MRSC removes that problem but costs write latency and gives up transactions. That is a real
trade-off for an order-placement transaction, so it has to be designed around.

Optimistic locking with the Enhanced Client is unreliable across Regions on MREC (last writer wins).
The SDK docs warn about exactly this.

### 8.2 DAX

DynamoDB Accelerator: an in-VPC, write-through cache cluster with a DynamoDB-compatible API, for
microsecond reads of hot items. It caches only **eventually consistent** reads. Strongly consistent
reads and transactions pass through. It adds a cluster to run and pay for. For a broker it is rarely the
right first tool. Balances and orders need strong reads, and reference data (instruments, FX
pairs) is usually better cached in-process (Caffeine) or in ElastiCache. Consider it for very
read-heavy, staleness-tolerant workloads where you want no cache code. Check current SDK v2 client support.

### 8.3 Backups

- **PITR** (continuous backups): restore to any second in the recovery window, configurable from **1 to
  35 days**. A restore always creates a **new table**, so plan the cut-over (config switch, re-attach
  streams, alarms, IAM, auto scaling).
- **On-demand backups** and AWS Backup for long-term retention, cross-account and cross-Region copies, and
  vault locks (ransomware protection).
- **Deletion protection** on production tables. PITR does not help if the table was deleted carelessly
  without a backup policy.
- Export to S3 (from PITR) for analytics and audits without consuming table capacity.

### 8.4 Encryption

- Encryption at rest is always on. You choose the key: AWS-owned (default, free), AWS-managed (`aws/dynamodb`),
  or **customer-managed KMS key**. The CMK gives you a key policy, CloudTrail on every use, and the ability to
  revoke access by disabling the key. Typical in regulated environments, with KMS request costs.
- TLS in transit. Use a **VPC gateway endpoint** so traffic does not leave the AWS network, and restrict
  the table to that endpoint with policy conditions.
- **Client-side / attribute-level encryption** (AWS Database Encryption SDK) for PII such as names, tax IDs
  and IBANs that even DynamoDB operators and broad IAM roles must not read. Encrypted attributes cannot
  be used in key conditions unless you use the SDK's searchable-encryption beacons.

### 8.5 IAM fine-grained access

- Resource ARNs: the table, `table/.../index/*` (Query on a GSI needs it), the stream ARN.
- `TransactWriteItems` is authorised per inner action (`PutItem`, `UpdateItem`, `ConditionCheckItem`, ...).
- Condition keys: **`dynamodb:LeadingKeys`** (partition key values the caller may touch: e.g. only
  `ACCT#*`, or only the caller's own id in a multi-tenant table), **`dynamodb:Attributes`**
  (which attributes may be read or written), `dynamodb:Select`, `dynamodb:ReturnValues`.
- Deny `Scan`, `DeleteItem` and `DeleteTable` to application roles explicitly. See
  [`iam.tf`](snippets/terraform/iam.tf).
- Tables can also have resource-based policies, useful for cross-account access. Check the docs for the current capabilities.

### 8.6 Cost model and typical cost mistakes

You pay for: reads and writes (on-demand requests or provisioned hours), **storage per GB-month (including
GSI storage and attribute names)**, GSI writes, transactions (2x), stream read requests (reads by
Lambda triggers are not charged as stream reads, check pricing), PITR and backups (per GB), global table replicated writes, data transfer
between Regions, DAX nodes, Contributor Insights, KMS requests for a CMK.

Typical mistakes:

1. **Scans on request paths**, or `Query + FilterExpression` used to select (§4.8).
2. **`ALL` projection everywhere**: every GSI duplicates the item, so storage and write cost multiply. Project
   what the access pattern needs (`KEYS_ONLY`/`INCLUDE`).
3. **Fat items**: 30 KB items that are read for one field (30 KB = 8 RCU per strong read). Split hot
   small data from cold large data into separate items. Move blobs to S3.
4. **Updating one attribute of a large item**: billed on the full item size.
5. **Too many GSIs** or GSIs on attributes that change constantly (each change = delete + insert in the index).
6. **Transactions everywhere** "to be safe": twice the cost and more conflicts. Use a conditional single-item write when it is enough.
7. **Strongly consistent reads by default**: double the cost where eventual is fine (history screens).
8. **Provisioned capacity sized for the peak 24/7**, or on-demand with no max-throughput guard, so a
   runaway job becomes a bill.
9. Forgetting **TTL** on ephemeral items, so storage grows forever.
10. Long attribute names on billions of items (`transactionSettlementCurrencyCode` vs `ccy`, but keep it readable, it is a trade-off).
11. Global tables replicating data that only one Region needs.

---

## 9. Decision guide for a broker

| Criterion | DynamoDB | Aurora (PostgreSQL) | MongoDB (Atlas / DocumentDB) | Cassandra / Keyspaces |
|---|---|---|---|---|
| Data model | key-value / wide-column items | relational | documents | wide-column |
| Query flexibility | low: designed per access pattern | high: SQL, joins, ad-hoc | medium-high: secondary indexes, aggregation pipeline | low: per-query tables |
| Transactions | up to 100 items, 2x cost | full ACID, serializable available | multi-document ACID (with performance cost) | lightweight transactions (Paxos) on one partition, expensive |
| Consistency | per request in Region; GSIs eventual | strong on writer, lag on replicas | configurable read/write concerns | tunable per query |
| Scale | effectively unlimited, horizontal, no ops | vertical writer + read replicas; Limitless / DSQL for more | sharding (operational choices) | horizontal, very high write throughput |
| Ops | serverless, no patching, no connections to manage | instances or Serverless v2, failover, connection pooling (RDS Proxy) | managed if Atlas; DocumentDB is API-compatible, not MongoDB itself | self-managed is heavy; Keyspaces is serverless |
| Latency | single-digit ms at any scale | low ms, degrades with contention and joins | low ms | low ms writes |
| Reporting | export / stream to analytics | native SQL (plus replicas) | aggregation pipeline | poor |
| Lambda friendliness | excellent (HTTP API, no connection pool) | needs RDS Proxy / Data API | connection management needed | driver-based |

**How I would split Acme Invest:**

| Service / data | Store | Reasoning |
|---|---|---|
| order-service: orders, trades, idempotency, buying-power projection | **DynamoDB** | Known access patterns, high write rate, key-based, spiky at market open; conditional writes give state-machine safety; streams give CDC to Kafka. |
| portfolio-service: cash **ledger**, positions of record, statements | **Aurora PostgreSQL** | Double-entry postings with invariants, reconciliation with custodians and banks, regulatory reports: SQL, constraints, joins, serializable transactions. Auditors understand it. |
| pricing-service: latest quotes, FX rates | in-memory / ElastiCache, optional DynamoDB for "latest by instrument" | Read fan-out on popular instruments is a cache problem. Tick history goes to a time-series/analytics store (S3 + Athena, or a TSDB). |
| notification-service: per-user inbox | **DynamoDB** with TTL | `PK=USER#u, SK=ts`, simple, cheap, expires on its own. |
| market data tick history at very high write rates | Cassandra/Keyspaces or a time-series database | Append-heavy, partition by instrument + time bucket. |
| KYC document metadata with evolving schemas per country | MongoDB is a reasonable fit; DynamoDB or Postgres JSONB also work | Flexible documents. Postgres `jsonb` often wins because the rest of KYC is relational. |
| Fraud / beneficial-ownership graph | Neptune / Neo4j | Graph traversal questions. |

Rule of thumb for the interview: **"DynamoDB for high-scale, well-understood, key-based OLTP; a relational
database for money-of-record, invariants and anything people will want to query in ways we cannot predict."**
Aurora DSQL (distributed, PostgreSQL-compatible, GA since May 2025) narrows the gap for multi-Region
SQL. Check its current PostgreSQL feature limitations before proposing it.

---

## 10. Java: Enhanced Client, snippets and local testing

### 10.1 The Enhanced Client in brief (AWS SDK for Java 2.x, `dynamodb-enhanced`)

- `TableSchema.fromBean(Foo.class)`: mutable bean with `@DynamoDbBean`, no-arg constructor, getters/setters.
- `TableSchema.fromImmutableClass(Foo.class)`: `@DynamoDbImmutable(builder = Foo.Builder.class)`. Every
  non-static, non-`Object` method is treated as an attribute getter. The builder needs matching setter
  names and a `build()` method, plus either a public no-arg constructor or a static `builder()` on the class. AWS
  documents immutable classes and Lombok `@Value @Builder`. **Java records work** with the same mapping,
  because record accessors are plain getters, the mapper annotations (target `METHOD`) propagate from
  record components to accessors, and you add a nested `Builder`. Do not add extra instance methods to the record (or
  mark them `@DynamoDbIgnore`). See [`PositionItem`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/PositionItem.java).
  This is verified against the SDK's introspector source, but **compile and test it against your SDK version**.
- `TableSchema.builder(...)` (static schema): no reflection, best cold start (Lambda), most verbose.
- `EnhancedDocument` API: schemaless, JSON-friendly access when there is no class.
- Build `TableSchema`s **once**. Reflection per call is slow.
- Default extensions: `VersionedRecordExtension` and `AtomicCounterExtension`. **Passing custom
  extensions replaces the defaults**, which silently turns off optimistic locking unless you add it back.
- `updateItem(item)` writes the whole object. Null attributes are **removed** by default (`ignoreNulls=false`).
  That is handy for sparse indexes (null the GSI keys and the item leaves the index) and dangerous for
  partial updates (a half-filled object wipes attributes). For targeted updates use the low-level client with an `UpdateExpression`.
- Spring: there is no official Spring Data DynamoDB module. Use the SDK directly (as here) or Spring Cloud
  AWS's DynamoDB integration (a template over the Enhanced Client). Avoid unmaintained community
  repositories that hide the key design behind JPA-like interfaces.

### 10.2 Snippet map

| File | Shows |
|---|---|
| [`Keys.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/Keys.java) | the whole key grammar; fixed-width sortable timestamps; shard function; client request token |
| [`OrderItem.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/OrderItem.java) | `@DynamoDbBean` with 3 GSIs, `@DynamoDbVersionAttribute`, sparse key maintenance |
| [`PositionItem.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/PositionItem.java) | Java **record** with `@DynamoDbImmutable` and builder |
| [`OrderRepository.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/OrderRepository.java) | conditional put (idempotent create), optimistic-lock update, low-level conditional cancel with `REMOVE`, GSI query with `BETWEEN` + descending + cursor pagination, sparse-index query, sharded fan-out with virtual threads, adjacency-list Query |
| [`PositionRepository.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/PositionRepository.java) | Query on PK + `begins_with`, overloaded-GSI query, `BatchWriteItem` with unprocessed-item retries |
| [`OrderPlacementWriter.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/OrderPlacementWriter.java) | **transaction**: idempotency key + cash (or shares) reservation + order insert, interpreting `CancellationReasons` |
| [`FillWriter.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/FillWriter.java) | exactly-once fill application: dedupe item + optimistic lock + atomic `ADD` upsert |
| [`AccountOverviewReader.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/AccountOverviewReader.java) | heterogeneous item collection → sealed interface + pattern matching |
| [`PageCursor.java`](snippets/order-service/src/main/java/com/acme/invest/order/persistence/PageCursor.java) | HMAC-signed opaque cursor for `LastEvaluatedKey` |
| [`DynamoDbConfig.java`](snippets/order-service/src/main/java/com/acme/invest/order/config/DynamoDbConfig.java) | Spring Boot wiring, timeouts, schemas built once |
| [`TradingTableIT.java`](snippets/order-service/src/test/java/com/acme/invest/order/persistence/TradingTableIT.java) | Testcontainers + DynamoDB Local: idempotency, insufficient funds, duplicate fill, optimistic lock, pagination |
| [`OrderStreamHandler.java`](snippets/order-stream-lambda/src/main/java/com/acme/invest/order/stream/OrderStreamHandler.java) | Streams-triggered Lambda → Kafka with partial batch failure |
| [`dynamodb.tf`](snippets/terraform/dynamodb.tf) | table, 3 GSIs (`key_schema`), TTL, stream, PITR, CMK, on-demand max throughput, deletion protection, Contributor Insights |
| [`stream_lambda.tf`](snippets/terraform/stream_lambda.tf) | event source mapping with filter, partial batch response, bisect, retries, on-failure SQS, IteratorAge alarm |
| [`iam.tf`](snippets/terraform/iam.tf) | least privilege, explicit denies, `LeadingKeys` / `Attributes` fine-grained access |

Dependencies (use the AWS SDK BOM and pin versions; check the latest):

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>software.amazon.awssdk</groupId>
      <artifactId>bom</artifactId>
      <version>${aws.sdk.version}</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
<dependencies>
  <dependency><groupId>software.amazon.awssdk</groupId><artifactId>dynamodb-enhanced</artifactId></dependency>
  <dependency><groupId>software.amazon.awssdk</groupId><artifactId>dynamodb</artifactId></dependency>
  <!-- tests -->
  <dependency><groupId>org.testcontainers</groupId><artifactId>junit-jupiter</artifactId><scope>test</scope></dependency>
  <!-- Lambda module: com.amazonaws:aws-lambda-java-core, aws-lambda-java-events, org.apache.kafka:kafka-clients, jackson-databind -->
</dependencies>
```

(Testcontainers 2.x renamed several artifacts, e.g. `testcontainers-junit-jupiter`. Use the names for your version.)

### 10.3 Local testing: DynamoDB Local vs LocalStack

| | DynamoDB Local (`amazon/dynamodb-local`) | LocalStack |
|---|---|---|
| Scope | DynamoDB API only (incl. transactions, GSIs, streams API) | many AWS services together (DynamoDB, Streams → Lambda, SQS, SNS, ...) |
| Startup / weight | fast, single JAR in a container | heavier |
| Account | none | recent releases require an auth token, also in CI (older tagged images still run without one) |
| Use for | repository and transaction logic tests (as in `TradingTableIT`) | end-to-end wiring tests (stream → Lambda → queue) |

Neither emulates throttling, partition limits, GSI propagation delay, real latency, IAM evaluation
or (necessarily) the newest features. They test **logic**. Validate capacity and hot keys with a load test
against a real table, with Contributor Insights on. Testcontainers gives each test run a clean emulator. Isolate
tests with random partition keys instead of truncating tables (DynamoDB has no truncate).

---

## 11. Common mistakes / red flags

- Designing tables like normalised SQL tables (one per entity, foreign keys, "we will join in the service").
- Starting from entities instead of **access patterns**. No access-pattern table in the design doc.
- `Scan` on a request path. `FilterExpression` used to select rather than to trim.
- Low-cardinality or time-based **partition keys** (`status`, `date`, `country`), which become hot partitions.
- `Instant.toString()` or locale-formatted numbers inside sort keys (non-fixed-width → wrong order).
- Read-modify-write that reads from a **GSI** (eventually consistent) and writes to the table.
- `PutItem` for "create" with no `attribute_not_exists` (silent overwrite on retry).
- Atomic counters (`ADD`) on money/positions without a dedupe guard (double count on retry).
- Ignoring `UnprocessedItems` / `UnprocessedKeys` from batch calls.
- Treating `Limit` as "page size of results". Assuming an empty page means the end.
- Returning `LastEvaluatedKey` raw to clients.
- Relying on TTL for exact-time expiry, or putting TTL on regulated records.
- Using transactions for everything (2x cost, conflicts), or expecting them across Regions or services.
- Stream consumers that are not idempotent, have unbounded retries (stuck shard), or have no `IteratorAge` alarm.
- Global tables (MREC) with writes to the same item from several Regions on money/state data (last writer wins).
- Passing custom Enhanced Client extensions and losing optimistic locking without noticing.
- `ALL` projections on every GSI. Fat items. Blobs inside items.
- Building the cash ledger of record in DynamoDB "because the rest is there".
- One table shared by several microservices.

---

## 12. Interview questions

**1. How does DynamoDB decide where an item lives, and why does it matter for design?**
It hashes the partition key to pick a partition. Items with the same partition key are stored together,
sorted by sort key. Each key value has a throughput ceiling (about 3,000 RCU / 1,000 WCU), so the partition
key must have high cardinality and even access. Otherwise you get hot partitions that throttle while the table has spare capacity.

**2. Query vs Scan vs GetItem?**
GetItem fetches one item by full key. Query reads one partition key's items, optionally narrowed by a sort-key
condition, ascending or descending, 1 MB per page. Scan reads the whole table or index. Production
request paths use GetItem/Query only. Scan is for backfills and maintenance.

**3. Why is a filter expression not a substitute for a key condition?**
It runs after the read and after the 1 MB page limit. You pay for every item read, and pages can come back empty.
Selection must be in the key condition or in a sparse index, so cost is proportional to the result.

**4. Walk me through your single-table design for orders.**
Orders at `ORDER#id/ORDER` for consistent by-id access, trades as `ORDER#id/TRADE#ts#tradeId` (adjacency,
one Query for order + fills). GSI1 overloaded: `ACCT#a / ORDER#ts#id` for history newest-first with
BETWEEN, `ACCT#a / TRADE#...` for statements, `INSTR#isin / ACCT#a` for holders. GSI2 sparse for open
orders. GSI3 sparse and write-sharded for the end-of-day sweep. Idempotency keys in their own partition with TTL.
Every one of the 17 access patterns is one GetItem/Query.

**5. How do you make order creation idempotent?**
The client sends an Idempotency-Key. In one TransactWriteItems: put `IDEMP#account#key` with
`attribute_not_exists(PK)` storing orderId and request hash, reserve cash conditionally, put the order
with `attribute_not_exists`. On cancellation, reason[0] = duplicate → return the original orderId (or
reject if the hash differs). `ClientRequestToken` additionally covers SDK retries within 10 minutes.

**6. How do you implement optimistic locking?**
A numeric `version` attribute. Read it, then write with `ConditionExpression version = :read` and
`SET version = :read + 1`. On `ConditionalCheckFailedException` re-read, re-apply the business rule, retry
a bounded number of times. The Enhanced Client's `@DynamoDbVersionAttribute` does it for you.
Alternatively put the rule in the condition itself (`status IN (...)`).

**7. What are the limits and costs of transactions?**
Up to 100 distinct items, 4 MB, same account and Region, never the same item twice. Each item costs 2x (prepare
+ commit), and capacity is charged even on cancellation. Failures come as `TransactionCanceledException` with
ordered `CancellationReasons`, and the SDK does not retry them. They are not atomic across Regions in global tables,
and MRSC does not support them.

**8. Atomic counter for filledQuantity: any problem?**
`ADD` is atomic but not idempotent. A redelivered fill double-counts. Pair it, in one transaction, with a
conditional insert of a deterministic dedupe item (trade id from the venue), or condition on a
last-applied sequence number.

**9. What is a sparse index and when would you use one?**
A GSI only contains items that have its key attributes. Set the attribute to include the item and remove it to
exclude it. Use it for small "active" subsets of large collections: open orders, pending KYC, failed
payments. It replaces filter expressions and keeps the index small and cheap.

**10. LSI or GSI?**
Almost always GSI: it can be added later, has any partition key and its own capacity. An LSI only if you need
strongly consistent reads with an alternative sort order inside a partition. It must be created with the table,
it caps item collections at 10 GB, and it stops adaptive capacity from splitting item collections.

**11. You see throttling but the table uses 20% of its capacity. What is going on?**
A hot partition key (or a hot GSI key, which throttles base writes too). Find it with Contributor Insights.
Fix the key design: higher cardinality, write sharding with suffixes, caching for read-hot keys, time in
the sort key instead of the partition key.

**12. On-demand or provisioned for a broker?**
On-demand for new or unpredictable services: instant scaling up to 2x the previous peak, warm throughput
before known events, and max-throughput caps as a cost guard. Provisioned with scheduled scaling before market
open and target tracking when load is steady and high, since it is cheaper at high utilisation, especially with
reserved capacity. Decide with real CloudWatch data, and revisit after AWS's on-demand price cut.

**13. How do you publish events reliably when an order changes?**
DynamoDB Streams with `NEW_AND_OLD_IMAGES`, a Lambda event source mapping filtered to order items,
mapping to a public versioned event keyed by orderId into Kafka. Per-item ordering, at-least-once
processing, so consumers dedupe on `orderId:version`. Partial batch failures, bisect, bounded retries,
on-failure destination, and an IteratorAge alarm because records expire after 24 h. It replaces a
transactional outbox because the write itself is the event source.

**14. Global tables: how are conflicts handled, and is that OK for balances?**
MREC uses last writer wins per item, with async replication of about a second. That is not acceptable for
concurrent writes to balances or order state, so use a home Region per account (single writer per item). MRSC replicates
synchronously across 3 Regions with RPO 0 and rejects conflicting concurrent writes, but it does not
support transactions or TTL and adds write latency.

**15. When would you not use DynamoDB?**
Unknown or evolving query needs, reporting and ad-hoc analytics, invariants across many rows (a ledger),
complex many-to-many queries, small relational data owned by a relational team, large blobs, or when
strongly consistent secondary-index reads are required.

**16. How do you paginate an API backed by DynamoDB?**
Cursor-based: pass `LastEvaluatedKey` back as `ExclusiveStartKey`, wrapped in an opaque, signed
cursor tied to the caller's partition. `Limit` bounds items evaluated. Empty pages with a cursor are
possible. No offsets or cheap total counts, so design the UI for "load more".

**17. How do you test DynamoDB code?**
Unit-test the key grammar and mapping. Run integration tests with Testcontainers + DynamoDB Local for conditions,
transactions, pagination and sparse indexes, with random partition keys per test. Use LocalStack when you need the
stream → Lambda wiring. Load-test against a real table for throttling and hot keys, because emulators do not model capacity.

**18. How does TTL work and what would you use it for?**
A Number attribute in epoch seconds. Items are deleted asynchronously, typically within a few days, at
no WCU cost, and show up in the stream as service deletions. Use it for idempotency keys, sessions, inbox
messages and caches. Never for records you must retain. Filter on the attribute if exact expiry matters.

---

## 13. Explain it in 60 seconds

"DynamoDB is a managed key-value and wide-column store that gives single-digit millisecond latency
at any scale, as long as every request is a lookup by key. So I don't start from entities, I start
from access patterns. For Acme Invest's order-service I listed seventeen of them. Orders sit in their
own partition so lookups by id are strongly consistent, and trades share that partition so one
Query returns an order with its fills. An overloaded GSI gives each account's history newest-first.
A sparse GSI holds only open orders, and a write-sharded one serves the end-of-day sweep without a hot key.
Correctness comes from conditional writes. `attribute_not_exists` makes creates idempotent, a version
attribute gives optimistic locking, and one transaction writes the idempotency key, reserves the
cash and inserts the order, all or nothing, at double the write cost. Streams feed a Lambda that
publishes to Kafka, so there's no dual write. The things I watch are hot partitions, filter
expressions, GSI write amplification and the 400 KB item limit. And I keep the cash ledger and
reporting in Aurora, because invariants across many rows and ad-hoc SQL are not DynamoDB's job."
