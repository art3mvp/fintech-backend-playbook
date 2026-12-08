# 07 - System design: from scratch, out loud, in 45 minutes

## What you must be able to say

1. "I run every design through the same loop: requirements, estimates, API, data, high-level boxes, two deep dives, failure modes, trade-offs, evolution, and I say out loud which phase I am in."
2. "In a broker the hard part is rarely throughput. It is correctness under retries and partial failure: idempotent commands, a state machine nobody can bypass, a saga with compensations, and reconciliation as the safety net."
3. "I pick consistency per piece of data: money and positions are strongly consistent inside one owner; prices, valuations and notifications are eventually consistent, and I make that lag explicit to the user."
4. "Every building block I add has a reason I can point to in the numbers or the requirements. If I cannot name its failure mode, I should not draw it."
5. "Existing systems evolve incrementally: strangler fig, CDC instead of dual writes, shadow traffic, feature flags, and an ADR that records why, so the change is reversible and reviewable."

## How this directory is organised

| File | What it is for |
|------|----------------|
| `README.md` (this file) | The interview framework, the time budget, the scripts, estimation, mistakes, questions |
| [building-blocks.md](building-blocks.md) | Each building block in a few paragraphs: what it is, when to use it, its trade-off and its failure mode |
| [domain-primer.md](domain-primer.md) | Payments to investing: order types, lifecycle, venues, settlement, custody, corporate actions, regulation |
| [designs/01-order-placement.md](designs/01-order-placement.md) | Order placement and execution for a retail broker |
| [designs/02-portfolio-valuation.md](designs/02-portfolio-valuation.md) | Real-time portfolio valuation with streaming prices |
| [designs/03-price-alerts.md](designs/03-price-alerts.md) | Price alerts and notifications for millions of alerts |
| [designs/04-recurring-investments.md](designs/04-recurring-investments.md) | Recurring investments (savings plans): scheduler at scale |
| [evolving-architectures.md](evolving-architectures.md) | Strangler fig, monolith to services, sync to events, new country, zero-downtime migration, flags, ADRs |
| [adr/0000-template.md](adr/0000-template.md), [adr/0012-...](adr/0012-migrate-positions-with-cdc-not-dual-writes.md) | ADR template and one filled example |
| `snippets/` | The design as code (links below) |

Depth on specific technologies lives elsewhere; here the focus is reasoning and trade-offs:
Kafka in [../03-kafka-event-driven/](../03-kafka-event-driven/), DynamoDB in [../04-dynamodb-nosql/](../04-dynamodb-nosql/),
Aurora in [../05-aurora-sql/](../05-aurora-sql/), AWS services in [../06-aws-serverless-and-managed/](../06-aws-serverless-and-managed/),
observability in [../08-monitoring-observability/](../08-monitoring-observability/), REST in [../09-rest-api-design/](../09-rest-api-design/),
money/FX/time zones in [../10-multicurrency-and-localization/](../10-multicurrency-and-localization/), retries and circuit breakers in code in [../14-resilience-and-security/](../14-resilience-and-security/).

### Snippets: "the design" mapped to code

| Design idea | File |
|-------------|------|
| Idempotent order endpoint (key claim + order + outbox in one transaction) | [OrderController.java](snippets/src/main/java/com/acme/invest/order/api/OrderController.java), [PlaceOrderService.java](snippets/src/main/java/com/acme/invest/order/app/PlaceOrderService.java), [OrderApiExceptionHandler.java](snippets/src/main/java/com/acme/invest/order/api/OrderApiExceptionHandler.java) |
| Schema that makes retries harmless (idempotency keys, fills PK, outbox, inbox) | [V1__orders_idempotency_outbox.sql](snippets/src/main/resources/db/migration/V1__orders_idempotency_outbox.sql) |
| Order state machine: enum with allowed transitions + sealed events + immutable aggregate | [OrderStatus.java](snippets/src/main/java/com/acme/invest/order/domain/OrderStatus.java), [OrderEvent.java](snippets/src/main/java/com/acme/invest/order/domain/OrderEvent.java), [Order.java](snippets/src/main/java/com/acme/invest/order/domain/Order.java) |
| Token-bucket rate limiter (in-process) and its distributed Redis version | [TokenBucketRateLimiter.java](snippets/src/main/java/com/acme/invest/common/ratelimit/TokenBucketRateLimiter.java), [token_bucket.lua](snippets/redis/token_bucket.lua) |
| Event envelope (ids, versions, correlation/causation, trace) | [EventEnvelope.java](snippets/src/main/java/com/acme/invest/common/events/EventEnvelope.java), [order-placed.example.json](snippets/src/main/resources/events/order-placed.example.json) |
| Exactly-once scheduling of recurring runs, holidays, DST, month-end | [V2__recurring_plans.sql](snippets/src/main/resources/db/migration/V2__recurring_plans.sql), [NextRunCalculator.java](snippets/src/main/java/com/acme/invest/recurring/NextRunCalculator.java), [RecurringRunMaterializer.java](snippets/src/main/java/com/acme/invest/recurring/RecurringRunMaterializer.java) |
| Decision record | [adr/0012-migrate-positions-with-cdc-not-dual-writes.md](adr/0012-migrate-positions-with-cdc-not-dual-writes.md) |

The plain-Java snippets (domain, rate limiter, envelope, `NextRunCalculator`) were compiled and exercised with JDK 21.
The Spring/JDBC ones target Spring Boot 3.2+ (`JdbcClient`) and were not compiled here.

---

## 1. The framework (45-minute budget)

The interviewer is scoring four things: do you **scope** before building, do you **reason with numbers**,
do you **know the failure modes**, and can you **communicate trade-offs**. The framework exists so that
you never forget one of them under pressure, and so that you can say where you are ("I'll park that and
come back in the deep dive").

```mermaid
flowchart LR
    A[1. Clarify<br/>0-5 min] --> B[2. Estimate<br/>5-8]
    B --> C[3. API + data model<br/>8-13]
    C --> D[4. High-level design<br/>13-22]
    D --> E[5. Deep dives x2<br/>22-35]
    E --> F[6. Failure modes<br/>35-39]
    F --> G[7. Trade-offs<br/>39-41]
    G --> H[8. Evolution + questions<br/>41-45]
```

The budget is a guide, not a contract. If the interviewer drags you into a deep dive at minute 10,
follow them, but first leave a one-line high-level sketch so the deep dive has a context.

### Phase 1: Clarify requirements (0-5 min)

Goal: turn a vague prompt into a bounded problem with a written list on the board.

**Functional** (what the system does). Ask for the 3-5 core use cases and explicitly park the rest.
**Non-functional** (how well). For a broker, always cover:
- **Correctness/consistency:** what must never happen (double buy, selling shares you do not have,
  showing someone else's portfolio)?
- **Latency:** per user action (placing an order vs loading a chart differ by 10x in tolerance).
- **Availability:** during market hours vs outside; "can we degrade to read-only?".
- **Scale:** users, actions per user, peak shape (market open!).
- **Durability/auditability:** regulators require reconstructing what happened and why.
- **Geography/regulation:** which countries, data residency, currencies.

What to say:
> "Before drawing anything I want to agree on scope. Functionally I hear: place market and limit
> orders, see status, cancel. I'll leave out options, short selling and margin unless you want them.
> Non-functionally, the thing that must never happen is a duplicated order or a debit without an
> order, so I'll treat correctness as priority one, then availability during market hours, then
> latency. Is a p99 of a few hundred milliseconds to *accept* an order reasonable, with execution
> being asynchronous?"

Always end the phase by **reading back** the list and asking "anything I missed that you care about?"

### Phase 2: Estimate scale (5-8 min)

Goal: derive 3-4 numbers that will drive decisions (peak writes/s, peak reads/s, storage/year,
fan-out). Round aggressively; state assumptions; finish each number with **"so what"**.

What to say:
> "Let me size it quickly so the design is driven by numbers. I'll round everything to one significant digit."
> ... "So peak is about 1.5k orders per second. That fits comfortably on one relational primary,
> which means I do not need to shard the order store on day one; the real pressure is reads, 20x
> higher, so I'll plan a read model and caching."

See section 2 below for the worked example and the numbers to memorise.

### Phase 3: API and data model (8-13 min)

Goal: name the entry points and the core entities with their keys. This is where you show
idempotency, pagination, and ownership of data.

What to say:
> "Three endpoints: POST an order with an Idempotency-Key header, GET an order, DELETE to request a
> cancel, plus a stream for status updates. The order table is keyed by orderId, with an index on
> accountId and createdAt for the history screen. Who owns cash? Portfolio-service. So the order
> service never writes balances; it asks for a reservation."

Keep entities to the 4-6 that matter. Mark for each: owner service, primary key, the access
pattern that needs an index, and whether it is mutable state or an append-only log.

### Phase 4: High-level design (13-22 min)

Goal: boxes and arrows for the happy path, end to end, labelled sync vs async.

What to say:
> "I'll walk one request through the system... The client calls the API gateway, which
> authenticates and rate-limits; order-service records the order and an event in one transaction;
> the event flows through Kafka to portfolio-service for the cash reservation..."

Draw the **happy path first**, then annotate. Label each arrow: protocol, sync/async, and what
guarantees it has (at-least-once, ordered per key...).

### Phase 5: Deep dives (22-35 min)

Goal: show depth on the 2 hardest parts. Pick them yourself if the interviewer does not:
> "The two places where this can go wrong are the cash reservation under retries and the fan-out of
> status updates. Which would you like first?"

For each deep dive: the problem, 2-3 options, the choice and why, the code-level detail that proves
you have done it (unique constraint, conditional write, partition key, sequence number).

### Phase 6: Failure modes (35-39 min)

Goal: walk the diagram box by box: "what if this dies, is slow, or delivers twice?"

What to say:
> "Let me go box by box. If order-service dies after committing but before publishing, the outbox
> relay publishes on restart, so nothing is lost. If Kafka redelivers, consumers dedupe on eventId.
> If the venue never answers, the order sits in ROUTED and a timeout job queries the venue for the
> order status; we never assume."

The four questions per box: **crash** (before/after commit), **slow** (timeouts, backpressure),
**duplicate** (idempotency), **out of order** (versions). Plus: **region loss** and **bad deploy**.

### Phase 7: Trade-offs (39-41 min)

Goal: name what you gave up. Senior signal = you volunteer the downside of your own design.

What to say:
> "The main trade-off: I accept orders asynchronously, so a client may see ACCEPTED then REJECTED a
> few hundred milliseconds later for insufficient funds. I mitigate with an advisory buying-power
> pre-check. The alternative, a synchronous reservation, gives a cleaner UX but couples order
> acceptance to portfolio-service availability."

### Phase 8: Evolution and wrap-up (41-45 min)

Goal: show you think beyond v1: 10x scale, a new country, a new product line.

What to say:
> "At 10x the first thing to break is the hot partition of popular instruments in the price fan-out,
> then the single order primary at market open; I'd shard orders by accountId. For a new country,
> data residency means a regional deployment of the account-bound services..."

Then: "To summarise in 30 seconds: ..." (have the spoken summary of every design ready: each design
file ends with one).

### Whiteboard checklist

Tick these before you say "done". Missing items are the usual follow-up questions.

- [ ] Functional and non-functional requirements written down, scope cut stated
- [ ] 3-4 numbers with "so what" (peak writes/s, peak reads/s, storage/year, fan-out)
- [ ] API with idempotency on every state-changing call, pagination on lists
- [ ] Data model: owner, keys, indexes, mutable vs append-only
- [ ] Happy path drawn end to end, arrows labelled sync/async + delivery guarantee
- [ ] Source of truth for every piece of data identified (and who may write it)
- [ ] Consistency model stated per data type (strong for money/positions, eventual for views)
- [ ] Every async hop: outbox or equivalent on the producer, dedup on the consumer, ordering key
- [ ] State machine for the core entity, with terminal states
- [ ] Timeouts, retries with backoff and jitter, circuit breakers on external dependencies
- [ ] Reconciliation job vs external source of truth (venue, custodian, bank)
- [ ] Failure walk: crash, slow, duplicate, out-of-order, region down, bad deploy
- [ ] Security: authN/authZ, PII, encryption, audit trail
- [ ] Observability: the 3-4 business metrics you would alert on (not only CPU)
- [ ] Trade-offs named, rejected alternatives named
- [ ] Evolution: 10x, new country, new product

---

## 2. Back-of-envelope estimation

### Numbers worth memorising

These are **orders of magnitude** for reasoning, not specifications. Hardware, instance types and
managed-service limits change; for anything you would commit to, benchmark or check the current docs.

**Time conversions**

| Quantity | Value | Shortcut |
|----------|-------|----------|
| Seconds per day | 86,400 | ~10^5 |
| 1 million per day | ~12 per second | divide by 10^5, multiply by ~1.2 |
| 100 million per day | ~1,200 per second | |
| Seconds per year | ~3.15 x 10^7 | "pi times 10 million" |
| US cash equities regular session | 09:30-16:00 ET = 6.5 h = 23,400 s | |
| Xetra continuous trading | 09:00-17:30 CET = 8.5 h = 30,600 s | |
| Trading days per year | ~250 | |

**Latency ladder (rough, per operation)**

| Operation | Order of magnitude |
|-----------|-------------------|
| CPU cache reference | ~1 ns |
| Main memory reference | ~100 ns |
| Serialize/deserialize a small JSON object in the JVM | ~1-10 us |
| NVMe SSD random read | ~10-100 us |
| Round trip within one data centre / availability zone | ~0.1-0.5 ms |
| Round trip between availability zones in one region | ~1 ms (low single-digit ms) |
| Redis GET over the network | ~0.2-1 ms |
| Indexed primary-key lookup in a relational DB | ~1-5 ms including network |
| Round trip Europe <-> US East | ~70-100 ms |
| Round trip Europe <-> Asia-Pacific | ~150-300 ms |

**Capacity rules of thumb (verify for your hardware)**

| Component | Rough capacity | Why it matters |
|-----------|----------------|----------------|
| One stateless JVM service instance (simple JSON + 1-2 DB calls) | 1k-5k req/s | Number of pods at peak |
| One relational primary (simple indexed OLTP writes) | thousands to low tens of thousands of tx/s | When to shard |
| One Redis node (simple GET/SET) | ~100k ops/s | Cache layer sizing |
| One Kafka partition | several to tens of MB/s | Partition count = parallelism ceiling for a consumer group |
| One WebSocket server instance | tens of thousands of idle connections, fewer if chatty | Fan-out fleet size |

**Sizes**

| Thing | Size |
|-------|------|
| UUID | 16 bytes binary, 36 chars as text |
| Order row incl. indexes | ~0.5-1 KB |
| Event envelope as JSON | ~0.5-2 KB |
| Price tick (binary/compact) | ~50-100 bytes; ~300 bytes as JSON |

**Peak factors:** design for **peak**, not average. Retail trading is bursty: the market open (first
minutes), the close, macro announcements, and "meme" days. A peak of 5-10x the session average at
the open, with a further 2-3x on exceptional days, is a reasonable *assumption to state*; say that
you would calibrate it with real traffic data.

### Worked example: Acme Invest order flow

Assumptions (say them out loud and write them down):
- 4 M funded accounts; on a normal day 15% place at least one order -> 600 k traders.
- 2.5 orders per trader per day -> **1.5 M orders/day**.
- Most orders arrive during the European session (8.5 h ~ 30 k s), with US-listed instruments
  extending it; use 30 k s for the average.
- Reads (order status, portfolio, history) are ~20x writes.
- ~1.3 fills per order (partial fills).

Derivation:

| Quantity | Calculation | Result | So what |
|----------|-------------|--------|---------|
| Average order rate | 1.5 M / 30 k s | ~50 orders/s | trivial on average |
| Peak order rate | 50 x 10 (open) x 3 (news day) | **~1.5 k orders/s** | one relational primary still fits; burst handling (queueing, autoscaling ahead of the open) matters more than sharding |
| Peak reads | 1.5 k x 20 | **~30 k reads/s** | read models and caches; do not read the order primary for every screen |
| Peak execution events | 1.5 k x 1.3 | ~2 k fills/s | partitions sized for this x headroom |
| Order storage | 1.5 M x ~1.5 KB (order + fills + key) | ~2.3 GB/day -> **~0.6 TB/year** | fits one cluster for years; plan archival because retention is multi-year |
| Event volume on Kafka | 1.5 M x ~6 events x 1 KB | ~9 GB/day, x3 replication ~27 GB/day | 7-day retention ~0.2 TB: cheap |

The conclusion is the valuable part:
> "Storage and average throughput are not the problem. The design pressure comes from three things:
> the burst at market open, the 20:1 read ratio, and correctness under retries. That's where I'll
> spend the deep dives."

Estimation tips:
- Round to one significant figure and powers of ten. Nobody checks the third digit.
- Always write units. "1.5k" of what, per what?
- Separate **average** from **peak** and say which one each component is sized for.
- Storage needs **retention**: investment firms keep records for years (MiFID II record-keeping is
  generally five years; national rules can extend it: state it as "multi-year, check with compliance").
- Fan-out multiplies: 200 k connected clients x 20 instruments on screen x 1 update/s = 4 M messages/s,
  which is why you conflate (see design 02).

---

## 3. Building blocks at a glance

Full explanations with trade-offs and failure modes: [building-blocks.md](building-blocks.md). The one-line "when":

| Block | Reach for it when... | Watch out for... |
|-------|----------------------|------------------|
| Load balancer (L4/L7) | more than one instance; TLS termination; routing by path | sticky sessions hide state problems; health checks that lie |
| Cache (cache-aside, write-through, refresh-ahead) | read-heavy, tolerant to staleness | invalidation, stampede, caching money that must be exact |
| SQL | invariants across rows, transactions, ad-hoc queries | single-primary write ceiling |
| NoSQL (key-value/document) | known access patterns, huge scale, simple keys | joins and new queries are expensive later |
| Replication | read scaling, HA | replica lag -> read-your-writes violations |
| Partitioning/sharding | one node cannot hold the writes or data | hot keys, cross-shard transactions, resharding |
| Consistency models | always: state it per data type | "eventual" without a bound is not a requirement |
| CAP / PACELC | explaining what happens during a partition and in normal latency | CAP is about partitions only; PACELC adds the normal case |
| Idempotency | every retried command, every consumer | keys without request-hash check; TTL shorter than retries |
| Queue vs log | work distribution vs event history and replay | using a queue when you need replay or ordering |
| Rate limiting | protect the platform and fairness per client | per-instance limits multiplied by instance count |
| Circuit breaker | a dependency is failing; fail fast to protect threads | breaker per instance; no fallback defined |
| Backpressure | producer faster than consumer | unbounded queues hide the problem until OOM |
| Distributed lock | rarely; mutual exclusion across instances | leases expire under GC pauses; use fencing tokens or a DB constraint |
| ID generation | unique, sortable, no coordination | auto-increment leaks volume; random UUIDv4 fragments B-tree indexes |
| CDC | propagate DB changes without dual writes | schema coupling; slot/log retention |
| Read models (CQRS) | many read shapes, high read load | lag; rebuild strategy |

---

## Common mistakes / red flags

- **Drawing boxes before asking a single question.** It signals you solve the problem you know, not the one asked.
- **No numbers, or numbers with no "so what".** Estimation that does not change a decision is theatre.
- **"Kafka guarantees exactly-once" said as if it covered your database writes.** Kafka transactions cover
  read-process-write *within Kafka*; side effects in your DB need idempotency/inbox. Say "exactly-once *effect*".
- **Dual writes** (write DB, then publish; or call service A then B) without outbox/CDC. Ask "what if we crash in between?"
- **Treating a timeout as a failure.** A timeout is *unknown outcome*. With money or orders you must query or
  reconcile, never blindly retry with a new id or assume nothing happened.
- **Distributed locks for correctness** without fencing. Prefer a unique constraint or a conditional write.
- **Caching balances or positions used for trading decisions.** Cache for display; decide on the source of truth.
- **Using `double` for money**, or ignoring currency in sums. Every amount is `Money(BigDecimal, Currency)`.
- **Ignoring market hours and calendars**: orders placed at 03:00, DAY order expiry, holidays, DST.
- **No state machine**: status updated by whoever arrives last, so a late ROUTED overwrites FILLED.
- **One global everything**: one Kafka topic partition, one cache key for "all prices", one lock.
- **No reconciliation.** Every system that mirrors an external truth (venue, custodian, bank) needs a daily
  (and intraday) reconciliation and a break-handling process.
- **Microservices by default.** For a team of five, a modular monolith with clear module boundaries is often
  the better first answer; say when you would split.
- **Hand-waving security and audit.** In finance, "who did what when, and why was it allowed" is a requirement.
- **Running out of time without a summary.** Always keep two minutes for the spoken summary.

---

## Interview questions

1. **How do you structure a 45-minute system design interview?**
   Clarify (FR/NFR, scope cuts) for ~5 min, estimate the 3-4 numbers that drive decisions, define API and
   data model, draw the happy path, deep-dive the two riskiest parts, walk failure modes box by box, name
   trade-offs and rejected options, close with evolution and a 30-second summary. I narrate the phase I am in.

2. **What is the difference between exactly-once delivery and exactly-once effect?**
   Delivery across a network can be at-most-once or at-least-once; you cannot make a message arrive exactly
   once in general because acks can be lost. You get an exactly-once *effect* by combining at-least-once
   delivery with idempotent processing: dedup by a stable id (inbox table, unique constraint, conditional write)
   in the same transaction as the side effect.

3. **How would you make a POST /orders endpoint idempotent?**
   Require an Idempotency-Key header scoped per account. In one DB transaction: insert the key with a hash of
   the request (`ON CONFLICT DO NOTHING`); if it existed, compare hashes (different body -> 422) and return the
   stored result; otherwise create the order and write the outbox event. Keys live longer than the client retry
   window. See `PlaceOrderService.java`.

4. **Sync reservation or async saga for cash when placing an order?**
   Sync gives immediate "insufficient funds" but couples order acceptance to portfolio-service availability and
   latency, and a timeout leaves you in an unknown state anyway. Async (outbox -> reserve -> validated) is more
   resilient; I add an advisory pre-check on a local read model for UX. I would choose sync only if both live in
   one service/DB, where it is a local transaction.

5. **When would you choose SQL over DynamoDB for the order store?**
   SQL when I need multi-row invariants (order + idempotency key + outbox atomically), ad-hoc queries for
   operations and compliance, and the write rate fits one primary (it does here: ~1.5k/s peak). DynamoDB when
   access patterns are fixed and simple, scale is huge or spiky, and I can model invariants with conditional
   writes and transactions on few items. Both can work; I'd justify by access patterns.

6. **Explain CAP and PACELC with a broker example.**
   CAP: during a network partition you choose between consistency and availability. For cash reservations I
   choose C: better to reject an order than to oversell cash. PACELC adds: else (no partition) you trade latency
   vs consistency. For prices and valuations I choose low latency and accept staleness.

7. **How do you guarantee per-order ordering of events?**
   Use orderId as the partition key so all events of one order go to one partition, consumed by one consumer at
   a time; carry an aggregate version so consumers can drop stale or detect gaps; and protect the state with a
   state machine that rejects illegal transitions.

8. **A fill arrives for an order you have marked CANCELLED. What do you do?**
   The venue is the source of truth for executions: a fill that raced with a cancel is real. That is why, in
   our model, a cancel *request* does not move the order to CANCELLED; only the venue's confirmation does (real
   brokers add an explicit PENDING_CANCEL state). Until then fills are applied normally and only the remaining
   quantity gets cancelled. A fill after a *confirmed* cancel is rejected by the state machine, parked, and raised
   as a reconciliation break, because either the venue or our books are wrong and a human must decide.

9. **How do you avoid a cache stampede on popular instrument prices?**
   Request coalescing (single-flight per key), refresh-ahead before TTL expiry, TTL jitter, and serving stale
   while revalidating. For prices specifically, push (subscribe to updates) beats pull-and-cache.

10. **Why be careful with distributed locks?**
    A lock holder can pause (GC, network) past its lease; another node takes the lock; both act. Without a
    fencing token checked by the resource, the lock gives a false sense of safety. Prefer making the operation
    itself safe: a unique constraint, a conditional update on a version, or single-writer partitioning.

11. **Queue or log for executions from the venue?**
    A log (Kafka): multiple independent consumers (orders, portfolio, notifications, reporting) need the same
    events, per-order ordering matters, and replay is valuable for rebuilding read models and investigating
    incidents. A queue (SQS) fits a work list where each job is done once by one worker and ordering is secondary.

12. **How would you migrate a table from a monolith to a new service without downtime?**
    CDC from the monolith DB to the new store, backfill from a consistent snapshot plus the stream from its
    log position, idempotent apply, continuous reconciliation, shadow reads, then cut reads over by cohort behind
    a flag, and only later move writes. Avoid application dual writes. See ADR-0012.

13. **How do you rate-limit order submission per account across 20 pods?**
    A token bucket keyed by account in Redis (atomic Lua script), or route by account to a single instance. In-pod
    limits multiply by pod count. Return 429 with Retry-After. Keep a coarser global limit at the gateway.

14. **What changes when you expand to a new country?**
    Data residency (where PII and records live), currency and FX, local trading calendars and venues, tax
    reporting, local regulator rules, language/time zones, and possibly a separate legal entity. Architecturally:
    country as a first-class dimension (config, not if-statements), regional deployments for resident data,
    per-country feature flags.

15. **How do you decide between a monolith and microservices for a new product?**
    Team size and ownership boundaries first, then independent scaling/deployment needs, then fault isolation. A
    modular monolith with enforced module boundaries gives most benefits early; split a module when it needs a
    different scaling profile, release cadence, or a different team owns it.

16. **What do you monitor for an order system?**
    Business metrics: orders accepted/s, rejection rate by reason, time NEW->VALIDATED and ROUTED->first fill,
    orders stuck in non-terminal states beyond a threshold, reconciliation breaks, outbox lag, consumer lag. Plus
    RED/USE for services. Details in ../08-monitoring-observability/.

---

## Explain it in 60 seconds

> "I approach system design with a fixed loop so I don't skip the parts that matter. First I clarify what the
> system must do and, more importantly for finance, what must never happen: duplicate orders, money moving
> without a matching record. Then I estimate a few numbers, peak writes, peak reads, storage, fan-out, and I
> always say what each number implies. For a broker it usually shows that throughput is modest but bursty at
> the open and reads dominate. I define the API with idempotency keys and a data model with clear ownership,
> draw the happy path with sync and async hops labelled, then go deep on the two riskiest parts, typically
> the order/cash saga and the real-time fan-out. I walk each box asking what happens if it crashes, is slow,
> or delivers twice, and the answers are always the same family: outbox, idempotent consumers, a state machine,
> timeouts treated as unknown, and reconciliation with the external source of truth. I finish by naming what I
> traded away and how the design evolves at 10x or in a new country."
