# Building blocks: what, when, why, and how they fail

Each block follows the same pattern: **what it is**, **when you reach for it**, **the trade-off**, **the
failure mode an interviewer will probe**, and **where it shows up in Acme Invest**. Technology depth
(Kafka configs, DynamoDB modelling, Aurora internals, AWS services) is in the sibling directories;
here the point is choosing and justifying.

---

## Load balancing

**What.** Spreads requests over instances and removes unhealthy ones.
- **L4** (TCP/UDP): routes connections, cheap, protocol-agnostic. Good for long-lived connections
  (WebSockets, FIX gateways) where you do not want the LB to parse traffic.
- **L7** (HTTP): routes by path/header/host, terminates TLS, can retry, rewrite, add auth. Most REST APIs.

**Algorithms.** Round robin (equal instances, equal requests), least outstanding requests (uneven
request cost, the sensible default for APIs with mixed endpoints), consistent hashing (you *want* the
same key on the same instance: local caches, per-account rate limiting, WebSocket session affinity).

**Trade-off.** Stickiness improves cache hit rate but makes scaling and failover uneven; a sticky
design that *requires* stickiness for correctness has hidden state.

**Failure modes.** Health checks that only check "process is up" keep sending traffic to an instance
whose DB pool is exhausted; health checks that check *every* dependency take the whole fleet out when
one shared dependency blips (cascading removal). Use a liveness check (process) and a readiness check
(can serve), and keep readiness focused on what the instance itself owns.

**Acme.** L7 load balancer/API gateway in front of order-service; L4 or WebSocket-aware routing for the
price streaming fleet (design 02).

---

## Caching strategies and invalidation

**Strategies.**
| Strategy | How | Good for | Risk |
|----------|-----|----------|------|
| Cache-aside (lazy) | app reads cache, on miss reads DB and populates | general reads | stale until TTL/invalidations; stampede on miss |
| Read-through | cache library loads on miss | same, less app code | same |
| Write-through | write to cache and DB synchronously | read-after-write freshness | write latency; caches data nobody reads |
| Write-behind | write to cache, flush to DB async | write bursts | data loss on cache failure: never for money |
| Refresh-ahead | refresh hot keys before expiry | predictable hot keys (top instruments) | wasted refreshes on cold keys |

**Invalidation options** (the hard part):
1. **TTL only**: simplest, bounded staleness = TTL. Good default when staleness is acceptable.
2. **Explicit delete on write**: delete (not update) the key after the DB commit. Deleting avoids
   racing writers leaving an older value in the cache. A small race remains (a reader repopulates with
   an old value just before the delete); a short TTL bounds it.
3. **Event-driven**: consume the change stream (CDC or domain events) and invalidate/update. Decouples
   writers from cache knowledge; lag equals consumer lag.
4. **Versioned keys**: key includes a version (`portfolio:{account}:v{n}`); writers bump the version,
   old entries simply age out. No delete race.

**Stampede / thundering herd.** When a hot key expires, thousands of requests hit the DB at once.
Mitigate with single-flight (one loader per key per instance), TTL jitter, stale-while-revalidate,
and refresh-ahead.

**Where caches are wrong in finance.** Anything a *decision* is based on: available cash for an order,
sellable quantity, limits. Cache those for *display* only; the decision reads the source of truth
inside the transaction that acts on it.

**Acme.** Instrument reference data (ISIN -> name, venue, currency, tick size): long TTL, event-driven
invalidation. Latest prices: in-memory, push-updated, not TTL-based. Portfolio valuation: computed
view, recomputed on price/position change (design 02).

---

## SQL vs NoSQL

Choose by **access patterns and invariants**, not fashion.

| Question | Leans SQL (Aurora/PostgreSQL) | Leans NoSQL (DynamoDB) |
|----------|-------------------------------|------------------------|
| Do I need multi-row/table atomicity? | Yes: order + idempotency key + outbox | Few items: DynamoDB transactions exist but are bounded; check current limits |
| Are queries known up front? | No / evolving, ops and compliance need ad-hoc SQL | Yes, a handful of key-based patterns |
| Write scale | fits one primary (thousands/s) | very high or very spiky, needs horizontal partitioning without ops effort |
| Relationships | rich, joins | denormalised, item collections |
| Operational model | instance sizing, failover, vacuum | serverless capacity, per-request pricing |

**A good interview answer:** "Orders and cash live in a relational store because the core invariants span
rows and the write rate fits one primary. Alert definitions (design 03) and per-user preferences are
key-value by userId with simple access patterns and very large cardinality: DynamoDB fits."

Depth: [../04-dynamodb-nosql/](../04-dynamodb-nosql/), [../05-aurora-sql/](../05-aurora-sql/).

---

## Replication

**What.** Copies of data on several nodes. **Why:** availability (failover) and read scaling.

- **Single-leader** (PostgreSQL, Aurora): one writer, replicas follow. Simple; writes limited to the leader.
  - **Synchronous** replication: commit waits for replicas -> no data loss on failover, higher write latency.
  - **Asynchronous**: faster, but failover can lose the last committed transactions (RPO > 0) and replicas lag.
- **Multi-leader / multi-region active-active**: writes in several places, requires conflict resolution.
  Avoid for money unless each record has a single *home* region that owns its writes.
- **Leaderless / quorum** (Dynamo-style): read/write quorums (R + W > N for overlap).

**Failure mode to mention: replica lag breaks read-your-writes.** The client places an order, the next GET
hits a lagging replica, the order "does not exist". Fixes: read from the leader for a short window after
a write (session stickiness), or carry a version/LSN and wait until the replica has it, or read the
client's own recent writes from the primary and everything else from replicas.

---

## Partitioning / sharding

**What.** Split data so each node owns a subset. **Why:** one node cannot hold the writes or the data.

**Choosing the key** is the whole game:
- Must spread load evenly (high cardinality, no hot values).
- Should keep data that is used together on the same shard (to avoid cross-shard transactions).
- Acme: `accountId` for orders, cash and positions: an order and the cash reservation it needs live on the
  same shard if co-located. `instrumentId` for prices and alert matching (design 03).

**Strategies.** Hash partitioning (even spread, no range scans), range partitioning (range scans, risk of
hot ranges e.g. time-based keys where "now" is hot), directory-based (a lookup table: flexible, extra hop).

**Hot keys.** A celebrity instrument (a stock everyone trades on news day) is a hot partition for
price fan-out and alert matching. Mitigations: split the key (`instrument#shard-n`) and aggregate, cache
in front, or give hot keys dedicated capacity.

**Resharding.** Use many more logical partitions than physical nodes (e.g. 1024 virtual shards) so that
growing means moving virtual shards, not rehashing every key. Consistent hashing gives the same property.

**Cost.** Cross-shard queries (scatter-gather), cross-shard transactions (sagas instead), operational
complexity. Do not shard until the numbers say so; say *what* would trigger it.

---

## Consistency models

Say the model **per data type**, and give a bound for anything eventual.

| Model | Meaning | Acme example |
|-------|---------|--------------|
| Linearizable (strong) | every read sees the latest committed write, as if one copy | cash reservation, order state transitions (within the owning service) |
| Sequential / per-key ordering | all observers see one key's updates in the same order | events of one order on one Kafka partition |
| Causal | effects never seen before their causes | "order filled" notification never before "order accepted" in the client timeline |
| Read-your-writes | a client sees its own writes | after placing an order, my order list shows it |
| Monotonic reads | a client never sees time go backwards | portfolio value view never jumps back to an older price version |
| Eventual | replicas converge if writes stop | valuations, price alerts, analytics; bound: "within 2 s at p99" |

The senior move: **strong consistency inside a service's own data, eventual between services,
with reconciliation as the backstop**.

---

## CAP and PACELC

**CAP:** when a **network partition** happens, a distributed data store must choose between
**Consistency** (refuse some requests) and **Availability** (answer, possibly with stale/conflicting data).
It says nothing about the normal, non-partitioned case, and "CA" is not a real option for a distributed
system, because partitions are not optional.

**PACELC:** if **P**artition, choose **A** or **C**; **E**lse, choose **L**atency or **C**onsistency.
This is more useful day to day: synchronous replication or quorum reads cost latency even without failures.

**How to use it in an interview:**
> "For cash reservations I'm PC/EC: during a partition I'd rather reject the order than risk
> overspending, and in normal operation I pay the latency of a strongly consistent write. For price
> display and valuation I'm PA/EL: show the last known price with its timestamp, never block."

---

## Idempotency

**What.** Doing an operation twice has the same effect as once. **Why:** every network call can time out
after the server succeeded, so clients and consumers *will* retry.

**Techniques.**
1. **Idempotency key** on commands (client-generated, per account), stored with a request hash and the result.
2. **Natural unique keys**: `(order_id, fill_id)`, `(plan_id, scheduled_for)`, `reservation_id = order_id`.
3. **Conditional writes**: `UPDATE ... WHERE version = ?` or DynamoDB condition expressions.
4. **Inbox / processed-events table** for consumers: insert eventId in the same transaction as the effect.
5. **Idempotent by design**: "set status to FILLED" is idempotent; "add 10 to balance" is not, unless keyed.

**Pitfalls.** Key retention shorter than the retry window; no request-hash check (same key, different
order: you would silently return the wrong order); generating the key on the server (useless for
client retries); idempotency only at the edge while internal consumers are not idempotent.

Code: `PlaceOrderService.java`. API conventions: [../09-rest-api-design/](../09-rest-api-design/).

---

## Queues vs logs

| | Queue (SQS, RabbitMQ) | Log (Kafka, Kinesis) |
|--|----------------------|----------------------|
| Model | work items; a message is consumed and deleted | append-only history; consumers track offsets |
| Consumers | competing consumers share the work | many independent consumer groups each see everything |
| Ordering | best-effort (FIFO variants exist with limits) | per partition |
| Replay | no (once acked, gone) | yes, within retention |
| Per-message retry/DLQ | native, per message | per partition: one poison message blocks the partition unless you route it aside |
| Scaling consumers | add workers freely | parallelism capped by partition count |

**Rule of thumb.** Events that several parts of the business care about and that you may need to replay:
**log**. Jobs that one worker must do once, with per-job retries and visibility timeouts: **queue**.
Acme: `executions.v1` is a log; "send this push notification" jobs can be a queue.
Depth: [../03-kafka-event-driven/](../03-kafka-event-driven/).

---

## Rate limiting algorithms

| Algorithm | How | Pros | Cons |
|-----------|-----|------|------|
| Fixed window counter | count per key per clock window (e.g. per minute) | trivial, one counter | boundary burst: 2x the limit across a window edge |
| Sliding window log | store each request timestamp, count those in the last N s | exact | memory per request |
| Sliding window counter | weighted mix of current and previous window counts | close to exact, O(1) memory | approximation |
| Token bucket | tokens refill at rate r up to capacity b; request consumes a token | allows controlled bursts, O(1), easy to explain | two parameters to tune |
| Leaky bucket (as queue) | requests queued, drained at a constant rate | smooths output | adds latency; queue can fill |

**Where to limit.** At the edge (gateway: per API key/IP, coarse), per account in the service (fairness:
"max 10 orders/s per account"), and on outbound calls to partners (protect the venue connection and
respect their limits). Return **429 with Retry-After**; make clients back off with jitter.

**Distributed.** Per-instance buckets multiply by instance count. Use a shared store (Redis + atomic Lua)
or route by key. Code: `TokenBucketRateLimiter.java`, `token_bucket.lua`.

---

## Circuit breakers

**What.** Wraps calls to a dependency; after enough failures (rate over a sliding window) it **opens**
and fails fast; after a wait it goes **half-open** and lets a few trial calls through; success closes it.

**Why.** Without it, a slow dependency holds your threads/connections until you fall over too
(cascading failure). Failing fast keeps your service responsive and gives the dependency room to recover.

**Design questions.** What is the **fallback**? (stale cached price with a flag; queue the request; clear
error message). Is the breaker **per instance** (usually yes, fine) and per **dependency endpoint**? Is
a business rejection (insufficient funds) counted as failure? It must not be.

Pair with **timeouts** (always explicit, shorter than the caller's), **retries** (only for idempotent calls,
exponential backoff + jitter, a retry budget), and **bulkheads** (separate pools per dependency).
Code-level depth: [../14-resilience-and-security/](../14-resilience-and-security/).

---

## Backpressure

**What.** A slower consumer signals a faster producer to slow down, instead of buffering without limit.

**Mechanisms.** Bounded queues that block or reject (429/503) when full; pull-based consumption (Kafka
consumers pull, so they naturally apply backpressure: lag grows instead of memory); reactive streams
`request(n)`; dropping or **conflating** when only the latest value matters (prices!).

**Choice per data type.**
- Orders: never drop. Bound and reject at the edge with a clear error; queue internally durably.
- Prices to a slow WebSocket client: conflate (keep only the latest price per instrument per client) and
  if the client still cannot keep up, disconnect it rather than buffering unboundedly.
- Notifications: queue durably; delay is acceptable, loss is not.

**Failure mode.** An unbounded in-memory queue "absorbs" the burst, then the JVM runs out of memory at the
worst possible moment and you lose everything in it.

---

## Distributed locks (and why to be careful)

**What.** Mutual exclusion across processes (Redis-based locks, ZooKeeper/etcd, DynamoDB lock tables,
DB advisory locks).

**Why careful.** A lock in a distributed system is a **lease**: it expires. The holder can stall (GC
pause, network partition, slow disk) past the lease; another node acquires the lock; now two nodes
believe they hold it. The classic fix is a **fencing token**: a monotonically increasing number issued
with each lock grant, and the protected resource rejects writes carrying an older token. If the resource
cannot check tokens, the lock gives efficiency, not safety.

**Prefer instead:**
- A **unique constraint** (`(plan_id, scheduled_for)`) or **conditional update** (`WHERE version = ?`).
- **Single-writer by partitioning** (Kafka partition per key; one consumer owns the key).
- `SELECT ... FOR UPDATE SKIP LOCKED` for work distribution within one database.

Use a lock for **efficiency** (avoid two nodes doing the same expensive but harmless work), not as the only
guard for **correctness**.

---

## ID generation

| Option | Properties | Use |
|--------|-----------|-----|
| DB sequence / auto-increment | compact, ordered; needs the DB; leaks business volume if exposed | internal surrogate keys |
| UUIDv4 (random) | no coordination; random inserts fragment B-tree indexes | public ids where order does not matter |
| UUIDv7 (RFC 9562) | time-ordered prefix + randomness; index-friendly; no coordination | good default for new entity ids |
| ULID | similar idea to UUIDv7, different encoding | same niche, older ecosystem |
| Snowflake-style (timestamp + worker id + sequence) | 64-bit, ordered, compact | very high rates; needs worker-id assignment and clock care |

**Interview points.** Client-visible ids should not be guessable sequences (enumeration, volume leak).
Time-ordered ids are index-friendly and roughly sortable, but **never** use id order as business time order
across nodes (clock skew). The idempotency key is *not* the entity id: the client chooses the key, the
server chooses the orderId.

---

## Change data capture (CDC)

**What.** Read the database's own change log (PostgreSQL logical replication/WAL, MySQL binlog,
DynamoDB Streams) and publish each committed change as an event.

**Why.** It is the reliable way to propagate changes **without dual writes**: if it is committed, it is
captured; if not, it is not. It powers the outbox relay, cache invalidation, search indexing, read
models and migrations.

**Trade-offs.** Raw CDC events are **table-shaped**, coupling consumers to your schema. Publish domain events
via an **outbox table** captured by CDC to get both atomicity and a stable contract. Operational care: log
retention (an abandoned PostgreSQL replication slot makes the primary retain WAL until the disk fills),
connector restarts (at-least-once: consumers must be idempotent), schema changes.

---

## Read models (CQRS)

**What.** Separate the write model (normalised, invariants, owned by one service) from one or more read
models shaped for queries (denormalised, possibly in another store), updated from events.

**Why.** Read and write needs diverge: the order service writes ~1.5k orders/s, but the app reads order
history, portfolio and P&L ~30k times/s in shapes the write model does not serve efficiently.

**Trade-offs.** Lag (state it and design the UX around it: "updated 1 s ago"), more moving parts, the need
to **rebuild** a read model from scratch (replay the log from the beginning or from a snapshot: this is
why log retention or compacted topics matter). Read-your-writes: return the result of the command directly
to the caller, or let the client poll/subscribe until the read model catches up to the returned version.

**Acme.** `buying_power_view` inside order-service (advisory pre-check), the portfolio valuation view
(design 02), the "my orders" list fed by `orders.v1`.

---

## Two patterns you will use in every design

**Transactional outbox.** Write the state change and the event in one local transaction; a relay (poller
or CDC) publishes the event. Guarantees: no event without state, no state without event; at-least-once
publication, so consumers dedupe. Depth in [../03-kafka-event-driven/](../03-kafka-event-driven/).

**Saga.** A multi-service business transaction as a sequence of local transactions, each with a
compensating action (reserve cash -> route order -> on reject, release cash). **Orchestrated** (a
coordinator with an explicit state machine: easier to reason about, single place to see status) vs
**choreographed** (services react to each other's events: looser coupling, harder to see the whole flow).
For order placement Acme uses orchestration inside order-service, because the order state machine *is*
the saga state.
