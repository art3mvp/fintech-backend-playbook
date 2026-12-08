# Resilience for financial backend services

## What you must be able to say

1. Every remote call has three outcomes: success, failure, and **unknown**; finance-grade design is mostly about handling "unknown" without losing or duplicating money.
2. Timeouts on everything, retries only on idempotent operations with exponential backoff and jitter, and a circuit breaker plus bulkhead so one slow dependency cannot take the whole service down.
3. Idempotency (keys + DB unique constraints + consumer dedup) is the precondition for retries, and the outbox plus sagas replace distributed transactions.
4. We degrade honestly: stale data is shown as stale, non-critical features switch off, but we never accept an order we cannot record or fake a success.
5. Reconciliation jobs, tested disaster recovery with explicit RTO/RPO, and a dependency criticality map are what turn "we think it is consistent and available" into evidence.

---

## 1. The failure model: what actually goes wrong

### The fallacies of distributed computing

The classic list of false assumptions engineers make about networks, with what each one costs in a broker:

| Fallacy | What breaks in Acme Invest |
|---|---|
| The network is reliable | A `POST /orders` to `execution-service` times out: did the order reach the venue or not? |
| Latency is zero | A chatty call graph (order → pricing → FX → pricing) turns 5 ms hops into a 400 ms request at p99 |
| Bandwidth is infinite | Fan-out of `prices.v1` to every consumer at market open saturates consumers, not the broker |
| The network is secure | Plain HTTP inside the VPC lets a compromised pod read tokens and orders (see security part) |
| Topology does not change | Pods move, IPs change, DNS caches go stale; a client that resolves DNS once keeps calling a dead IP |
| There is one administrator | The AWS region, the market venue, the IdP and the CDN each fail on their own schedule |
| Transport cost is zero | Serialisation, TLS handshakes and cross-AZ data transfer cost CPU, latency and money |
| The network is homogeneous | Mobile clients on 3G, a partner on an old TLS stack, a venue on FIX: each behaves differently |

### Failure types you must name

- **Crash failure**: the process is gone. Easy: timeouts and health checks catch it.
- **Omission**: a request or response is lost. The caller sees a timeout and cannot tell which one was lost.
- **Timing / gray failure**: the dependency is up but slow, or fails for 5% of requests. This is the dangerous one: health checks pass, threads pile up, and the problem spreads. *Slow is worse than down.*
- **Byzantine-ish failure**: wrong answers (a stale price, a corrupt message). Handled by validation, checksums, reconciliation.
- **Correlated failure**: all instances fail together (bad deploy, expired certificate, AZ outage, the same poison message for every consumer). Redundancy does not help against correlated failures; diversity, staged rollouts and isolation do.

### The "unknown outcome" problem

When `order-service` routes an order and the call times out, three things may have happened: the request never arrived, it arrived and failed, or it **arrived and succeeded but the response was lost**. You cannot distinguish them from the caller. The only safe strategies:

1. Make the operation **idempotent** so you can retry safely (send the same `orderId` / idempotency key again).
2. Or **query the state** before deciding ("do you have order X?"), and design the API so that is possible.
3. Never "assume failed and create a new one": that is how a customer ends up with two orders.

---

## 2. Timeouts everywhere

A call without a timeout is a resource leak waiting for a slow dependency. Every outbound interaction needs one:

| Interaction | Timeout(s) to set | Note |
|---|---|---|
| HTTP client | connect, read (response), and an overall deadline | `JdkClientHttpRequestFactory` + Resilience4j `TimeLimiter`; see [`PricingClientConfig`](snippets/src/main/java/com/acme/invest/order/pricing/PricingClientConfig.java) |
| DB connection pool | acquisition timeout (Hikari `connectionTimeout`) | Waiting for a pooled connection is a hidden queue |
| SQL statement | statement / query timeout | `spring.jpa.properties.jakarta.persistence.query.timeout` or `statement_timeout` in PostgreSQL |
| Kafka producer | `delivery.timeout.ms`, `request.timeout.ms`, `max.block.ms` | `send()` can block on metadata or a full buffer; check the current defaults in the Kafka docs |
| Redis | command timeout | A rate limiter that hangs is worse than no rate limiter |
| Locks / semaphores | `tryAcquire(timeout)` | Never wait forever for a permit |

### How to choose a timeout

1. **Start from the user-facing budget.** The mobile app waits 2 s for "place order". That is the total budget.
2. **Allocate it down the call graph.** Gateway 2 s → `order-service` handler 1.8 s → pricing call 300 ms per attempt × 2 attempts + backoff, DB 200 ms, outbox write included in the DB transaction.
3. **Base each value on measured latency of the dependency**: a timeout slightly above its p99 (or p99.9 for critical calls) under normal load. Below p99 you create your own failures; far above it you hold resources for nothing.
4. **Inner timeouts must be shorter than outer ones.** If the inner call can take longer than the caller waits, the work continues after nobody cares (wasted capacity) and retries pile on top.
5. **Propagate the deadline**, not just a fixed timeout: pass "you have 600 ms left" (header or gRPC deadline) so a downstream does not start work the caller has already abandoned.

Worked example: pricing p99 = 120 ms, p99.9 = 220 ms. Per-attempt timeout 300 ms, 3 attempts max, backoff up to 100-400 ms with jitter → worst case about 300 × 3 + ~500 = ~1.4 s, which fits inside the 1.8 s handler budget. If it did not fit, reduce attempts, not the timeout.

---

## 3. Retries, backoff, jitter, and retry storms

### What to retry

| Retry | Do not retry |
|---|---|
| Connection refused / reset, timeouts on idempotent calls | 400, 401, 403, 404, 409, 422: the dependency answered "no"; asking again will not change it |
| 503 Service Unavailable, 429 (after `Retry-After`) | 500 on a non-idempotent call without an idempotency key |
| `RetriableException` from the Kafka client | Business rejections (`INSUFFICIENT_FUNDS`, `MARKET_CLOSED`) |
| Optimistic lock conflicts (re-read, re-apply) | `CallNotPermittedException` (breaker open): retrying just spins |

### Backoff and jitter

- **Immediate retries** hit a struggling dependency at the worst moment.
- **Exponential backoff** (100 ms, 200 ms, 400 ms ...) gives it time, but if thousands of clients failed together they retry together, in synchronised waves.
- **Jitter** randomises the delay so retries spread out. "Full jitter", `random(0, min(cap, base × 2^attempt))`, gives the best spread and lowest total load; "decorrelated jitter" grows from the previous delay. Both are implemented by hand in [`JitteredBackoff`](snippets/src/main/java/com/acme/invest/resilience/JitteredBackoff.java) with a small loop in [`RetryExecutor`](snippets/src/main/java/com/acme/invest/resilience/RetryExecutor.java) (compiled and run: see [`JitteredBackoffDemo`](snippets/src/test/java/com/acme/invest/resilience/JitteredBackoffDemo.java)).
- In Resilience4j, `enableExponentialBackoff` + `enableRandomizedWait` together give exponential random backoff, with `exponentialMaxWaitDuration` as the cap: see [`application-resilience.yml`](snippets/src/main/resources/application-resilience.yml).
- Honour the server's `Retry-After` when present: it knows its own recovery better than your formula.

### Retry storms and amplification

Retries multiply load exactly when the system is weakest. With retries at several layers they multiply *each other*:

```mermaid
flowchart TD
    A["pricing-service slows down<br/>(GC pause, hot partition, DB failover)"] --> B["order-service calls exceed timeout"]
    B --> C["order-service retries x3"]
    C --> D["Gateway sees slow responses<br/>and retries x3"]
    D --> E["Mobile app shows error;<br/>users tap 'Buy' again"]
    E --> F["Load on pricing = 3 x 3 x users<br/>up to 9x+ the normal rate"]
    F --> G["pricing-service queues grow,<br/>latency rises further"]
    G --> B
    F -.->|"Breaks the loop"| H["Retry at ONE layer only<br/>+ jittered backoff<br/>+ retry budget (e.g. retries at most 10% of calls)<br/>+ circuit breaker opens<br/>+ server sheds load with 503/429"]
```

Rules that prevent storms:

1. **Retry at one layer only**, normally the one closest to the failing dependency. The gateway and the app should not also retry a non-idempotent call.
2. **Retry budget**: retries limited to a fraction of normal traffic (token-bucket style); when the budget is empty, fail fast.
3. **Circuit breaker** around the retried call so a clearly failing dependency gets no retries at all.
4. **Small max attempts** (2-3). The third retry rarely succeeds where the second failed; it mostly adds load.
5. **Server side**: shed load early (429/503 with `Retry-After`) instead of queueing work that will time out anyway.

---

## 4. Idempotency: the precondition for retries

An operation is idempotent if doing it twice has the same effect as doing it once. Retries, at-least-once Kafka delivery, user double-taps and outbox re-sends all mean **every state-changing operation will eventually be executed more than once**. Design for it.

### Three tools

| Tool | Example in Acme Invest | When |
|---|---|---|
| **Natural idempotency** | `PUT /orders/{id}/status`-style "set state", `cancel(orderId)` (cancelling a cancelled order is a no-op), upsert of a position by `(accountId, isin)` from an absolute snapshot | When the operation can be expressed as "set to X" instead of "add X" |
| **Client-supplied idempotency key** | `Idempotency-Key` header on `POST /orders`, stored with a hash of the request and the response | Creating things ("add", "place", "transfer") |
| **Consumer-side dedup store** | `processed_events(event_id PRIMARY KEY)` inserted in the same transaction as the side effect in `portfolio-service` | Kafka consumers (at-least-once delivery) |

### Idempotency key design (see [`IdempotencyService`](snippets/src/main/java/com/acme/invest/order/idempotency/IdempotencyService.java) and [`V7__idempotency_keys.sql`](snippets/src/main/resources/db/migration/V7__idempotency_keys.sql))

- The **database unique constraint** is the guarantee. "SELECT, and if absent INSERT" in Java is a race.
- **Same transaction** as the business write, so the key and the order exist together or not at all.
- **Scope the key** by account; the client generates it, so collisions and replays across customers must be impossible.
- **Store a hash of the request**: same key with a different body is a client bug → 422, never "return the old order".
- **Replay the stored response** (same status and body), with a header such as `Idempotent-Replayed: true`.
- **TTL longer than any client retry window** (24 h here), with a purge job; plus a second, natural guard (`UNIQUE (account_id, client_order_id)` on `orders`) in case keys are purged.
- **Never hold the transaction across a network call**: the order is persisted with an outbox row; routing to the market happens after commit.

### Consumer idempotency for Kafka

`portfolio-service` applies fills from `executions.v1`. A fill may be delivered twice (rebalance, producer retry, outbox re-send). The consumer inserts `fill_id` into a dedup table **in the same DB transaction** as the position update; on a duplicate key it skips. Kafka's idempotent producer and transactions protect the Kafka side only; your database side effects still need their own dedup.

---

## 5. Circuit breaker

A circuit breaker tracks the outcome of recent calls to a dependency and, when failures cross a threshold, **stops calling it for a while**: callers fail fast (or use a fallback) instead of waiting for timeouts, and the dependency gets breathing room to recover.

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> CLOSED: call succeeds / failure rate below threshold
    CLOSED --> OPEN: failure rate or slow-call rate >= threshold<br/>(after minimumNumberOfCalls in the sliding window)
    OPEN --> OPEN: calls rejected immediately<br/>(CallNotPermittedException -> fallback)
    OPEN --> HALF_OPEN: waitDurationInOpenState elapsed
    HALF_OPEN --> CLOSED: permitted trial calls succeed<br/>(failure rate below threshold)
    HALF_OPEN --> OPEN: trial calls fail
    CLOSED --> FORCED_OPEN: operator / kill switch
    FORCED_OPEN --> CLOSED: operator resets
```

Configuration choices and why (see [`application-resilience.yml`](snippets/src/main/resources/application-resilience.yml)):

- **Sliding window** (count- or time-based) and `minimumNumberOfCalls`: at low traffic, 2 failures out of 3 must not open the breaker.
- **Slow calls count as failures** (`slowCallDurationThreshold`, `slowCallRateThreshold`): gray failures show up as latency first.
- **Only record real failures**: a 4xx is the dependency working correctly. Recording 404s as failures opens the breaker during a burst of bad user input.
- **One breaker per dependency (and sometimes per operation)**: if pricing's "quote" endpoint fails but "instrument metadata" works, one shared breaker would block both.
- **Do not wire the breaker state into readiness**: if pricing is down, every `order-service` pod would go unready and the outage spreads to cancel and positions endpoints. `registerHealthIndicator: false`.
- Expose breaker state as metrics and alert on transitions to OPEN.

The annotated client [`PricingClient`](snippets/src/main/java/com/acme/invest/order/pricing/PricingClient.java) combines `@Retry`, `@CircuitBreaker`, `@TimeLimiter`, a thread-pool `@Bulkhead` and a fallback. Know the default aspect order: `Retry ( CircuitBreaker ( RateLimiter ( TimeLimiter ( Bulkhead ( call ) ) ) ) )`. So each retry attempt passes through the breaker, the time limit applies per attempt, and an open breaker short-circuits retries. A classic trap: declare the `fallbackMethod` on the **outermost** annotation (`@Retry`). If it sits on `@CircuitBreaker`, that inner aspect converts every failure into a fallback value before `Retry` sees it, so nothing is ever retried.

---

## 6. Bulkheads

Named after ship compartments: isolate resources so one failure floods one compartment, not the ship.

- **Thread-pool bulkhead**: calls to pricing run on a dedicated pool of N threads with a small queue. When pricing hangs, only that pool is exhausted; Tomcat request threads keep serving `cancel` and `GET positions`.
- **Semaphore bulkhead**: limits concurrent calls on the caller's thread. Cheaper; pairs with virtual threads.
- **Virtual threads change the picture**: with Java 21 virtual threads, the thread pool no longer caps concurrency. That is great for throughput, but it removes an accidental bulkhead: 10,000 virtual threads can now all hit a slow dependency or exhaust the DB connection pool. With virtual threads, **explicit semaphore bulkheads and connection-pool limits become your concurrency control**.
- **Other bulkheads**: separate connection pools per downstream, separate Kafka consumer groups for critical vs bulk topics, separate deployments for the order path and the reporting path, and at the largest scale **cell-based architecture** (customers partitioned into independent cells so a bad deploy or poison data hits one cell).

---

## 7. Rate limiting and load shedding

**Rate limiting** protects the service from a *client*; **load shedding** protects the service from *itself being overloaded*, regardless of who is calling.

| Algorithm | How | Pros | Cons |
|---|---|---|---|
| Fixed window counter | Count per minute | Trivial | Allows 2x the limit across a window boundary |
| Sliding window log | Store each request timestamp | Exact | Memory per request |
| Sliding window counter | Weighted current + previous window | Good approximation, cheap | Approximate |
| Token bucket | Tokens refill at rate r, capacity b; each request takes one | Allows bursts up to b, enforces average r | Two parameters to tune |
| Leaky bucket (queue) | Requests drain at a fixed rate | Smooth output | Adds queueing latency |

Acme Invest layers:

1. **Edge** (WAF / API gateway): coarse per-IP limits against floods and credential stuffing.
2. **Per customer** in `order-service`: token bucket in Redis keyed on the authenticated subject (10 burst, 2/s): [`RedisTokenBucketRateLimiter`](snippets/src/main/java/com/acme/invest/order/ratelimit/RedisTokenBucketRateLimiter.java) + [`token_bucket.lua`](snippets/src/main/resources/scripts/token_bucket.lua) + [`OrderRateLimitInterceptor`](snippets/src/main/java/com/acme/invest/order/ratelimit/OrderRateLimitInterceptor.java). The Lua script makes read-modify-write atomic and uses the Redis clock.
3. **Fail-open vs fail-closed** when Redis is unavailable is a business decision; for order placement we fail open (other layers still protect us), for login and exports we fail closed.
4. **Load shedding by priority**: under overload, reject low-value work first. Order of shedding in `order-service`: order history exports → list endpoints → new orders; **cancels are shed last** (a customer who cannot cancel during volatility is the worst outcome). Use concurrency limits (in-flight requests), not just request rates; adaptive limiters adjust the limit based on observed latency.
5. **Status codes**: 429 = "you, slow down" (client-specific); 503 = "I am overloaded" (everyone). Both with `Retry-After`.

---

## 8. Backpressure

Backpressure is the consumer telling the producer "slow down" instead of silently buffering. Without it, buffers grow until latency explodes or memory runs out.

- **Kafka is pull-based**: consumers fetch at their own pace, so a slow `portfolio-service` builds **consumer lag** rather than crashing. Lag is the backpressure signal: alert on it and autoscale consumers on it (up to the partition count).
- **Bounded queues everywhere**: an unbounded `LinkedBlockingQueue` in an executor is an outage that has not happened yet. Bounded queue + rejection policy = explicit backpressure.
- **Reactive streams** (Reactor/WebFlux) make demand explicit (`request(n)`); with Kafka listeners, use `max.poll.records` and pause/resume of partitions when a downstream is saturated.
- **Across HTTP**: 429/503 with `Retry-After` is backpressure; so is a circuit breaker opening.

---

## 9. Fallbacks and graceful degradation

The question to ask for every dependency: *"If this is down, what is the least harmful honest behaviour?"*

| May degrade (with a visible signal) | Must never happen |
|---|---|
| Show the last known price, **flagged stale** with its timestamp ("delayed") | Accept an order we cannot durably record (DB down → reject with 503, do not "queue in memory") |
| Portfolio valuation from last prices with an "as of 10:42" label | Execute against a stale price outside its tolerance (MARKET order notional check with a 15-minute-old price) |
| Disable charts, news, analytics, recommendations | Report a fill, cancel or transfer as successful before it is confirmed |
| Queue notifications (email, push) for later delivery | Fall back to a less secure path (skip auth, skip risk or limit checks, skip SCA) |
| Read-only mode: browse positions, no new orders | Show a cash balance computed from partial data as authoritative |
| Serve statements from yesterday's snapshot | Silently drop events (no DLQ, no alert) |

Fallback design rules:

- **Fallbacks must be simpler and more reliable than the primary path**; a fallback that calls another remote service can fail the same way.
- **Fallbacks need tests and monitoring**; a fallback that runs once a year is usually broken when needed.
- **Never fabricate**: [`PricingClient.lastKnownQuote`](snippets/src/main/java/com/acme/invest/order/pricing/PricingClient.java) returns a cached quote marked `stale=true` within a maximum age, otherwise it fails.
- **Fail fast to the user with a clear message** ("Trading temporarily unavailable, your existing orders are unaffected") beats a spinner and a timeout.

---

## 10. Cascading failures

How one slow dependency takes down a platform:

1. `pricing-service` latency goes from 50 ms to 5 s.
2. `order-service` threads block on it; its thread pool / connection pool fills.
3. Now *all* `order-service` endpoints are slow, including ones that never call pricing.
4. The gateway and other callers time out on `order-service`, and retry (more load).
5. Liveness probes time out → Kubernetes restarts pods → remaining pods get more load → they fall over too.
6. Autoscaling adds pods that all open new DB connections → the database hits its connection limit.

Defences map one-to-one: timeouts (1-2), bulkheads (3), retry discipline and breakers (4), **liveness probes that check only the process** (5), connection limits sized against the database, not the pod count (6), and load shedding at every tier.

---

## 11. Thundering herd and cache stampede

Retail brokers have predictable herds: market open (09:00 CET for Xetra/Euronext, 08:00 UK time for LSE), earnings releases, a viral stock.

- **Cache stampede**: a hot key (`quote:AAPL`) expires, and 2,000 concurrent requests all miss and hit `pricing-service` at once. Fixes:
  - **Request coalescing / single-flight**: one request recomputes, the others wait for its result (e.g. Caffeine `AsyncLoadingCache` per instance).
  - **Stale-while-revalidate**: serve the old value while one background refresh runs.
  - **Probabilistic early expiration**: refresh slightly before expiry with a probability that rises near the TTL.
  - **Jittered TTLs**: do not let 10,000 keys written at 09:00:00 all expire at 09:05:00.
- **Reconnect storms**: after a Kafka or Redis blip, every client reconnects at once. Jitter reconnect backoff too.
- **Scheduled herds**: 50 pods running a `@Scheduled` job at `0 0 * * *` all hit the DB at midnight. Use a distributed lock (ShedLock / advisory lock) and add jitter to schedules.
- **Pre-scaling**: autoscaling reacts in minutes; market open happens in a second. Use **scheduled scaling** before the open.

---

## 12. Distributed transactions: 2PC vs saga vs outbox

### Why not 2PC (XA)

Two-phase commit gives atomicity across resources, but: the coordinator is a blocking single point of failure (participants hold locks while in doubt), throughput suffers, and Kafka, DynamoDB and most HTTP APIs do not participate in XA anyway. In a microservice architecture it is almost never the answer.

### The dual-write problem and the transactional outbox

"Save the order, then publish `OrderPlaced` to Kafka" can fail between the two steps: order saved but no event (downstream never routes it), or event sent but the DB transaction rolled back (a phantom order). The **outbox** solves it: write the order **and** the event row in one local transaction; a relay (polling, or CDC with Debezium) publishes outbox rows to Kafka afterwards. Result: at-least-once publication, so consumers dedupe on the event id. See [`OutboxRelay`](snippets/src/main/java/com/acme/invest/order/outbox/OutboxRelay.java) and [`V8__recon_breaks_and_outbox.sql`](snippets/src/main/resources/db/migration/V8__recon_breaks_and_outbox.sql).

### Saga: a business transaction as a sequence of local transactions with compensations

```mermaid
sequenceDiagram
    autonumber
    participant C as Customer
    participant O as order-service
    participant P as portfolio-service
    participant E as execution-service
    participant V as Market venue

    C->>O: POST /orders (Idempotency-Key)
    O->>O: tx: insert Order NEW + outbox(OrderPlaced)
    O-->>C: 202 Accepted (orderId)
    O->>P: OrderPlaced (orders.v1)
    P->>P: tx: reserve cash (available >= notional) + outbox
    alt reservation ok
        P->>O: CashReserved
        O->>E: route order (status ROUTED)
        E->>V: new order (FIX / API)
        V-->>E: fill(s)
        E->>P: Fill (executions.v1): apply position, consume reservation
        E->>O: Fill: PARTIALLY_FILLED / FILLED
    else insufficient funds
        P->>O: CashReservationRejected
        O->>O: status REJECTED (compensation: nothing to undo yet)
    end
    Note over E,V: Venue rejects or order expires -> compensation: release the reserved cash.<br/>After a fill there is no "undo": a mistaken trade is corrected by a new, opposite trade<br/>handled as a business process (error account), not by a rollback.
```

- **Orchestration** (a coordinator, e.g. `order-service` owning the state machine) is easier to reason about and monitor for a critical flow like ordering. **Choreography** (services react to each other's events) has less coupling but the flow is implicit and hard to debug. Many teams orchestrate the core money flow and choreograph the side effects (notifications, analytics).
- **Semantic locks**: "reserved cash" is a visible intermediate state that prevents double-spend while the saga runs.
- **Compensations must themselves be idempotent and retryable**, and some steps are **pivot points** after which you can only go forward (a fill at the venue).

---

## 13. Consistency vs availability, per use case

CAP says that during a network partition you choose consistency or availability; PACELC adds that even without partitions you trade latency for consistency. The senior answer is that **the choice is per use case, not per system**:

| Use case | Choice | Why | How |
|---|---|---|---|
| Accept/place an order | Consistency (CP) | An accepted order must be durable and unique | Write to the primary (Aurora writer / DynamoDB conditional write); reject if unavailable |
| Cash reservation / buying power | Consistency | Two concurrent orders must not spend the same cash | Atomic conditional update on the primary; no replica reads |
| Display portfolio value | Availability (AP) | A slightly stale value with a timestamp is fine | Read replicas, caches, last prices |
| Price display | Availability | Freshness matters but a delayed price, labelled, beats an error | Cache + stale flag |
| Order history list | Availability, read-your-writes for the author | The customer must see the order they just placed | Read from primary for a short window after a write, or return the created order in the response |
| Notifications | Availability, at-least-once | Late is acceptable, lost is not | Outbox + retries + dedup |
| End-of-day statements | Eventual consistency, then reconciled | Produced after cut-off from a consistent snapshot | Batch from ledger, reconciled before release |

Know the concrete knobs: DynamoDB reads are eventually consistent by default and strongly consistent on request (not on global secondary indexes); Aurora replicas lag the writer, so do not check balances on a replica.

---

## 14. Reconciliation: the safety net

No matter how careful the code is, retries, partial failures, bugs and manual interventions eventually create drift. Finance accepts this and **proves consistency continuously** instead of assuming it.

| Reconciliation | Compares | Frequency |
|---|---|---|
| Internal projection vs ledger | `positions` vs sum of `position_ledger_entries` | Every 15 min ([`LedgerPositionReconciliationJob`](snippets/src/main/java/com/acme/invest/portfolio/reconciliation/LedgerPositionReconciliationJob.java)) |
| Orders vs executions | Every `FILLED` order has fills summing to its quantity; no fill without an order | Intraday |
| Internal vs venue/broker | Our executions vs the venue's trade report / drop copy | Intraday + end of day |
| Positions vs custodian | Our holdings per ISIN vs the custodian's statement | Daily |
| Cash vs bank | Customer cash ledger vs client money bank account balances | Daily |

Design points:

- **Consistent snapshot** where possible (same DB, one REPEATABLE READ transaction); across systems, compare as of a **cut-off time** and only raise a break if it **persists across two runs** (in-flight items resolve themselves).
- **Compare with `compareTo` for `BigDecimal`**: `10` and `10.000` are not `equals`.
- **Detect and record, do not auto-fix** money: breaks go to a table and an operator queue; auto-correction only for well-understood, low-risk classes, and even then audited.
- **Breaks are metrics**: alert on `recon.positions.breaks > 0`, track age of oldest open break.
- **Run on one instance** (advisory lock / ShedLock) and make the job idempotent (upsert breaks).

---

## 15. Graceful shutdown and zero-downtime deploys

### Graceful shutdown (see [`application-shutdown.yml`](snippets/src/main/resources/application-shutdown.yml) and [`order-service-deployment.yaml`](snippets/deploy/order-service-deployment.yaml))

1. Kubernetes sends SIGTERM and starts removing the pod from endpoints **in parallel**. A `preStop` sleep of a few seconds avoids receiving requests after we stopped accepting them.
2. Spring Boot's graceful shutdown stops accepting new requests and waits for in-flight ones up to `spring.lifecycle.timeout-per-shutdown-phase`. The Boot 3.4+ reference documents it as enabled by default; set `server.shutdown: graceful` explicitly anyway.
3. Kafka listener containers stop: finish the current record/batch and commit offsets, so the next owner of the partition does not reprocess much (and what it reprocesses is deduplicated anyway).
4. Schedulers stop, pools close. Kubernetes SIGKILLs at `terminationGracePeriodSeconds`; the sum of the above must fit inside it.

Readiness checks only what the pod needs to serve (its own DB); liveness checks only the process. Never put downstream services in either.

### Deployment strategies

| Strategy | How | Pros | Cons / when |
|---|---|---|---|
| Rolling | Replace pods gradually (`maxUnavailable: 0`, `maxSurge`) | Simple, no extra capacity cost | Old and new versions run together: APIs, events and schema must be compatible both ways; rollback is another rollout |
| Blue/green | Full new environment, switch traffic at once | Instant rollback by switching back | Double capacity during deploy; stateful parts (DB, Kafka consumers) are shared, so they still need compatibility |
| Canary | Send 1% → 5% → 25% → 100% of traffic to the new version, with automated analysis of error rate/latency | Limits blast radius of a bad release; data-driven | Needs good metrics and routing; low-traffic paths may not get enough canary signal |
| Feature flags | Deploy dark, enable per customer/segment | Decouples deploy from release; instant kill switch | Flag debt; flags must be tested in both states |

For a broker: **canary plus feature flags for the order path**, avoid deploying during market open, and keep a fast rollback.

**Database changes are the real zero-downtime problem**: use expand/contract. Add the new column (nullable), deploy code that writes both, backfill, switch reads, then drop the old column in a later release. Never rename or drop in the same release that stops using a column. Event schemas evolve the same way: only backward-compatible changes on `orders.v1`; breaking change → `orders.v2` with a migration period.

---

## 16. Capacity and autoscaling

- **Little's law**: concurrency = arrival rate × latency (L = λW). At 400 orders/s with 50 ms latency you hold 20 requests in flight. If pricing slows so each request takes 350 ms, you hold 140: the same traffic needs 7x the threads and connections. Latency increases are capacity incidents.
- **Headroom**: plan for peak (market open, volatile days, a meme stock) and for losing one AZ: with 3 AZs, each AZ's capacity must cover 50% of peak if one fails.
- **Scale on the right signal**: CPU for compute-bound services; in-flight requests / latency for I/O-bound ones; **consumer lag** for Kafka consumers (capped by partition count); queue depth for SQS workers.
- **Scaling lag**: new JVM pods need startup and warm-up (JIT); pre-scale with schedules before 09:00, and consider CDS/AOT and CRaC-style approaches for startup if relevant.
- **The database does not autoscale like pods**: `pods × pool size` must stay below the DB's connection limit (or use RDS Proxy). Autoscaling the stateless tier can kill the stateful tier.
- **Load test** at expected peak × safety factor, including the failure modes (one AZ gone, pricing slow).

---

## 17. Chaos engineering and game days

Chaos engineering is running **controlled experiments** to verify that the system behaves as you believe under failure.

1. Define steady state with business metrics (orders accepted per minute, p99 latency, zero recon breaks).
2. Hypothesis: "If pricing-service adds 2 s latency, order placement p99 stays under 1 s and we serve stale quotes."
3. Inject: latency, errors, pod kills, AZ loss, DB failover, Kafka broker loss, expired certificate, full disk. AWS Fault Injection Service (FIS) can do many of these on AWS resources.
4. Limit blast radius: start in staging, then a small slice of production outside market hours, with an abort condition.
5. Learn, fix, automate the experiment so it runs regularly.

**Game day**: a scheduled exercise where the team handles a simulated incident end to end, including people and process: paging, runbooks, communication, regulatory incident classification, failover and **restore**. Under DORA and the UK operational resilience regime, tested recovery is an expectation, not a nice-to-have.

---

## 18. Disaster recovery: RTO and RPO

- **RTO** (Recovery Time Objective): how long until the service works again.
- **RPO** (Recovery Point Objective): how much data (measured in time) you may lose.
- They are **business decisions per service**, derived from impact tolerance: order placement might be RTO 1 h / RPO ~0 (a lost accepted order is unacceptable); marketing content RTO 1 day / RPO 1 day.

| Strategy (common AWS terminology) | Idea | RTO/RPO | Cost |
|---|---|---|---|
| Backup and restore | Restore backups into a new environment | Hours / up to backup interval | Lowest |
| Pilot light | Data replicated, minimal core running in the DR region; scale up on failover | Tens of minutes | Low |
| Warm standby | Scaled-down full copy running in DR region | Minutes | Medium |
| Multi-site active/active | Both regions serve traffic | Near zero | Highest; hardest (conflicts, global ordering) |

Practical points:

- **Multi-AZ is high availability, not DR.** Region failure, account compromise, data corruption and ransomware need separate answers.
- **Replication copies corruption too**: a bad migration replicates to the standby in seconds. You also need point-in-time restore and immutable, isolated backups (separate account, vault lock).
- **Kafka in DR**: topic replication across regions (e.g. MirrorMaker 2 / MSK Replicator) does not preserve offsets one-to-one; consumers must be able to resume from a translated offset or reprocess idempotently.
- **A DR plan that has not been tested does not exist.** Restore drills measure the real RTO; record them.
- Check current figures for managed services (e.g. Aurora Global Database replication lag and failover times) in the AWS docs; do not quote numbers from memory.

---

## 19. Dependency criticality mapping

For each service, list every dependency, its criticality and the designed behaviour when it fails. This is the engineering view of "mapping" an important business service.

`order-service`:

| Dependency | Tier | Used for | If slow / down | Timeout | Fallback |
|---|---|---|---|---|---|
| Aurora (orders DB) | Critical | Persist orders, idempotency, outbox | Reject new orders (503); cancels too, since they must be recorded | 200 ms statement | None: never accept unrecorded orders |
| IdP JWKS | Critical | Verify tokens | Cached keys keep working; new key IDs fail | 1 s | Cached JWKS |
| pricing-service | High | Pre-trade notional check, display | Stale quote within 15 min; MARKET orders rejected if no fresh price | 300 ms | Last known quote, flagged |
| portfolio-service (via events) | High | Cash reservation | Orders wait in `NEW` (async), customer sees "pending" | n/a (async) | Queue in Kafka |
| execution-service (via events) | Critical for routing | Send to market | Orders stay `VALIDATED`; alert; no fake fills | n/a | None |
| Redis (rate limiter) | Medium | Per-customer limits | Fail open for orders | 50 ms | Edge limits only |
| notification-service | Low | Confirmations | Outbox retries later | async | Deferred |
| Kafka (MSK) | Critical (async path) | Outbox relay target | Outbox grows; orders accepted but not routed: alert on outbox age | producer timeouts | Outbox buffers |

Use the table to drive: timeouts and breakers per dependency, alerting priorities, game-day scenarios, DR scope, and the DORA/FCA mapping exercise.

---

## Common mistakes / red flags

- No timeout (or the default infinite one) on an HTTP client, JDBC call, or `Future.get()`.
- Retrying a non-idempotent `POST` without an idempotency key; retrying 4xx responses; retrying at every layer.
- Exponential backoff **without jitter**; no cap on backoff; no overall deadline.
- Circuit breaker counting 4xx as failures, or wired into readiness/liveness so a downstream outage restarts your pods.
- "We use virtual threads so we do not need bulkheads."
- Unbounded queues and in-memory buffering of orders "until the DB comes back".
- A fallback that fabricates data (default price, zero balance, "success").
- Dual writes (DB then Kafka) without an outbox; assuming Kafka exactly-once covers your database.
- Reconciliation that compares `BigDecimal` with `equals`, auto-corrects customer positions, or runs on every pod.
- RTO/RPO that nobody has measured in a restore drill; "Multi-AZ, so we have DR".
- Deploying a column drop together with the code that stops using it.

---

## Interview questions (resilience)

1. **A call to execution-service timed out. What do you do?** The outcome is unknown. Do not create a new order. Retry with the same order id / idempotency key (the receiver dedupes), or query the order status. Mark the order as "routing unknown" and let reconciliation with the venue settle it if needed.
2. **How do you pick a timeout value?** From the user-facing budget, allocated down the call graph, set slightly above the dependency's measured p99 (or p99.9), always shorter than the caller's timeout, and propagated as a deadline.
3. **Why jitter?** Exponential backoff alone keeps synchronised clients synchronised; they retry in waves. Jitter spreads retries over the window, cutting peak load on a recovering dependency.
4. **What is a retry storm and how do you stop one?** Retries multiply load when the system is weakest, and multiply across layers (3×3×3). Retry at one layer, small attempt counts, retry budgets, circuit breakers, and server-side load shedding with `Retry-After`.
5. **How do you implement idempotency for "place order"?** Client `Idempotency-Key`, stored with a request hash in a table with a unique constraint scoped by account, inserted in the same transaction as the order and outbox row; duplicates replay the stored response; different payload with the same key returns 422.
6. **Explain the circuit breaker states.** CLOSED counts outcomes in a sliding window; OPEN rejects calls immediately for a wait duration; HALF_OPEN lets a few trial calls through and closes or reopens based on them. Slow calls count as failures; 4xx do not.
7. **Bulkhead vs circuit breaker?** Bulkhead limits how many resources a dependency can consume (isolation, always on); circuit breaker stops calling a dependency that is failing (reaction to failure). You want both.
8. **Do virtual threads remove the need for bulkheads?** No, the opposite: they remove the thread pool as an implicit concurrency limit, so you need explicit semaphores and connection-pool limits.
9. **Token bucket vs fixed window?** Token bucket allows controlled bursts and enforces an average rate; fixed window is simple but allows double the limit across boundaries. For per-customer API limits, token bucket.
10. **What may a broker degrade, and what never?** May: stale prices flagged as such, non-critical features, delayed notifications, read-only mode. Never: accept an order it cannot record, trade on stale prices beyond tolerance, fake success, or skip security and risk checks.
11. **2PC vs saga vs outbox?** 2PC is blocking and unsupported by Kafka/most services. Outbox makes "DB change + event" atomic locally (at-least-once publication). Saga chains local transactions with compensations; orchestrate critical money flows.
12. **How would you compensate a filled order that should not have happened?** You cannot roll back a market trade. A new opposite trade, booked through an error/correction process with audit and customer communication. Compensation is a business process.
13. **Where do you choose consistency over availability?** Order acceptance and cash reservation: on the primary, reject if unavailable. Valuations, prices, history: availability with timestamps and staleness flags.
14. **Why do you need reconciliation if the code is correct?** Retries, redeliveries, partial failures, external parties and manual fixes create drift no single request sees. Reconciliation proves consistency and catches what tests cannot.
15. **Walk me through a zero-downtime deploy with a schema change.** Expand/contract: add nullable column, deploy dual-write, backfill, switch reads, remove old column in a later release; rolling or canary deploy with `maxUnavailable: 0`, graceful shutdown and readiness probes.
16. **What is the difference between RTO and RPO, and how do you validate them?** RTO is time to restore service, RPO is acceptable data loss. Validate with regular restore and failover drills that measure actual times.
17. **How do you prepare for market open?** Scheduled pre-scaling, warmed caches with jittered TTLs and request coalescing, load tests at peak, no deploys in the window, and load shedding that protects cancels.

## Explain it in 60 seconds

"In a broker, the network will fail and many failures are not errors but unknowns: you do not know whether an order reached the market. So I start with idempotency: client idempotency keys and unique constraints for writes, dedup tables for Kafka consumers. That makes retries safe, and I keep retries small, jittered, at one layer only, inside a strict timeout budget. Around each dependency I put a timeout, a bulkhead and a circuit breaker, so a slow pricing service costs us stale-but-labelled quotes, not the whole order service. I degrade honestly: never accept an order I cannot record, never fake a fill. Cross-service consistency comes from the outbox and sagas instead of distributed transactions, and reconciliation jobs prove that ledgers and positions agree. Operationally: graceful shutdown, canary deploys with expand/contract migrations, pre-scaling for market open, and RTO/RPO that we have actually measured in game days."
