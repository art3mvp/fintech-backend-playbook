# Concurrency essentials (Java 21)

> Snippets: [CompletableFutureDemo](snippets/src/main/java/com/acme/invest/syntax/concurrency/CompletableFutureDemo.java),
> [ExecutorsAndVirtualThreadsDemo](snippets/src/main/java/com/acme/invest/syntax/concurrency/ExecutorsAndVirtualThreadsDemo.java),
> [BalanceReservationDemo](snippets/src/main/java/com/acme/invest/syntax/concurrency/BalanceReservationDemo.java),
> [AtomicsAndCountersDemo](snippets/src/main/java/com/acme/invest/syntax/concurrency/AtomicsAndCountersDemo.java).

## 1. The three problems you are always solving

1. **Atomicity**: a compound action (check-then-act, read-modify-write like `count++`) must not interleave with another thread's.
2. **Visibility**: a write by one thread must become visible to another. Guaranteed by a *happens-before* edge: unlocking/locking the same monitor or lock, writing/reading the same `volatile`, `Thread.start/join`, completing a `Future`, putting into/taking from a concurrent collection.
3. **Ordering**: compilers and CPUs reorder instructions; happens-before also forbids the reorderings that would break you.

`volatile` gives visibility and ordering, **not atomicity** (`volatileCounter++` still loses updates).
`synchronized`, `Lock`, atomics and concurrent collections give all three for the operations they cover.

## 2. CompletableFuture composition

| Method | Analogy | Use |
|---|---|---|
| `supplyAsync(supplier, executor)` | start | async work returning a value. **Always pass an executor for I/O** |
| `thenApply(f)` | `map` | sync transform of the result |
| `thenCompose(f -> cf)` | `flatMap` | next step is itself async (avoids `CF<CF<T>>`) |
| `thenCombine(other, (a, b) -> ...)` | zip | join two independent futures |
| `allOf(cfs...)` | fan-in N | returns `CF<Void>`; then `join()` each (already complete) |
| `anyOf(cfs...)` | race | first to complete (e.g. hedged requests) |
| `exceptionally(ex -> fallback)` | catch | recover with a value |
| `handle((v, ex) -> ...)` | finally + map | always runs, sees result or error |
| `whenComplete((v, ex) -> ...)` | finally | side effect (metrics/logging), result unchanged |
| `orTimeout(d, unit)` / `completeOnTimeout(v, d, unit)` | deadline | fail with `TimeoutException` or default value (Java 9) |
| `join()` vs `get()` | | `join` throws unchecked `CompletionException`; `get` throws checked `ExecutionException`/`InterruptedException`; prefer `get(timeout)` at blocking boundaries |

Portfolio valuation in [CompletableFutureDemo](snippets/src/main/java/com/acme/invest/syntax/concurrency/CompletableFutureDemo.java):

```java
CompletableFuture.supplyAsync(() -> loadPositions(acc), io)
    .thenCompose(positions -> {
        var perPosition = positions.stream()
            .map(p -> CompletableFuture.supplyAsync(() -> loadQuote(p.isin()), io)
                .thenCombine(CompletableFuture.supplyAsync(() -> loadFxToEur(p.currency()), io),
                             (q, fx) -> q.price().multiply(BigDecimal.valueOf(p.qty())).multiply(fx)))
            .toList();                                            // materialise: all requests start now
        return CompletableFuture.allOf(perPosition.toArray(CompletableFuture[]::new))
            .thenApply(v -> perPosition.stream().map(CompletableFuture::join).reduce(BigDecimal.ZERO, BigDecimal::add));
    })
    .thenApply(total -> total.setScale(2, RoundingMode.HALF_EVEN));
```

Things to say:

- Without an executor, async stages run on `ForkJoinPool.commonPool()`, shared with parallel streams and sized for CPU work. Blocking I/O there starves the JVM. In Java 21 a `newVirtualThreadPerTaskExecutor()` is a natural I/O executor.
- Exceptions inside stages are wrapped in `CompletionException`; use `ex.getCause()` for the real one.
- A timeout completes the **future**, it does not stop the **task**. Cancel/interrupt explicitly if it matters, and set client-level timeouts (HTTP client, JDBC) too.
- `.map(supplyAsync).map(join)` in one stream pipeline is sequential (lazy, element by element). Collect the futures first.
- In Spring, the same composition is common in a facade calling pricing-service and portfolio-service; with virtual threads, plain blocking code on a virtual thread per request is often simpler and just as scalable.

## 3. ExecutorService

```java
ExecutorService pool = Executors.newFixedThreadPool(4);
try {
    Future<R> f = pool.submit(callable);
    R r = f.get(1, TimeUnit.SECONDS);            // bounded wait
    List<Future<R>> all = pool.invokeAll(tasks);  // waits for all
} finally {
    pool.shutdown();                              // stop accepting
    if (!pool.awaitTermination(5, TimeUnit.SECONDS)) pool.shutdownNow();   // interrupt stragglers
}
// Java 19+: try (var pool = Executors.newFixedThreadPool(4)) { ... }   close() = shutdown + wait
```

- A task's exception doesn't kill the pool; it surfaces as `ExecutionException` from `get()`. With `execute(Runnable)` it goes to the thread's uncaught-exception handler; with `submit` and nobody calling `get`, it is **silently lost**.
- `Executors.newFixedThreadPool` and `newCachedThreadPool` hide their queue: fixed uses an **unbounded** queue (memory risk under load), cached creates **unbounded threads**. In production prefer an explicit `ThreadPoolExecutor` with a bounded queue and a rejection policy, or virtual threads plus a `Semaphore` for back-pressure.
- Sizing platform pools: CPU-bound ≈ number of cores; I/O-bound needs many more threads, which is exactly what virtual threads remove from the equation.

## 4. Virtual threads (Java 21, JEP 444)

```mermaid
flowchart LR
    subgraph JVM
        VT1[virtual thread 1] -.mounted.-> C1[carrier thread 1]
        VT2[virtual thread 2] -.mounted.-> C2[carrier thread 2]
        VT3[virtual thread 3 - blocked on socket, unmounted, stack on heap]
        VT4[virtual thread 4 - waiting to run]
    end
    C1 --> OS1[OS thread]
    C2 --> OS2[OS thread]
```

- A virtual thread is a `Thread` scheduled by the JVM onto a small pool of carrier (platform) threads. When it blocks on I/O, sleep, or a `java.util.concurrent` lock, it **unmounts** and the carrier runs another one.
- Cheap enough to create **one per task**; never pool them. `Executors.newVirtualThreadPerTaskExecutor()`, `Thread.ofVirtual().start(r)`, `Thread.startVirtualThread(r)`. They are always daemon threads.
- They increase **throughput for blocking I/O** (thousands of concurrent calls to a custodian or market-data API with simple blocking code). They do **not** make CPU-bound work faster.
- Limit concurrency to a scarce resource with a `Semaphore`, not a small pool ([demo](snippets/src/main/java/com/acme/invest/syntax/concurrency/ExecutorsAndVirtualThreadsDemo.java): 10,000 tasks of 50 ms finish in well under 5 s; a 4-thread pool would need ~125 s).
- **Pinning on Java 21**: blocking while inside `synchronized` (or a native frame) keeps the carrier thread occupied. Under load this can exhaust carriers. On 21, prefer `ReentrantLock` around blocking I/O in hot paths; diagnose with the JFR event `jdk.VirtualThreadPinned`. JDK 24 removed pinning for `synchronized` ([JEP 491](https://openjdk.org/jeps/491)), but 21 is what you run.
- `ThreadLocal` still works, but with millions of threads heavy per-thread caches waste memory. `ScopedValue` and structured concurrency are preview in 21: don't use them in an interview.
- Spring Boot 3.2+ can run request handling on virtual threads via the `spring.threads.virtual.enabled` property (check the current docs for your version).

## 5. synchronized vs ReentrantLock vs atomics

| | `synchronized` | `ReentrantLock` | `AtomicLong` / `AtomicReference` (CAS) | `LongAdder` |
|---|---|---|---|---|
| Scope | method or block, released automatically | explicit `lock()`/`unlock()` in `finally` | one variable | one counter |
| Timeout / try | no | `tryLock()`, `tryLock(timeout)` | n/a (never blocks) | n/a |
| Interruptible wait | no | `lockInterruptibly()` | n/a | n/a |
| Fairness | no | optional (`new ReentrantLock(true)`, slower) | n/a | n/a |
| Conditions | one (`wait`/`notify`) | many (`newCondition()`) | n/a | n/a |
| Read/write split | no | `ReentrantReadWriteLock` | n/a | n/a |
| Virtual threads on 21 | blocking inside pins the carrier | no pinning | no blocking | no blocking |
| Best for | short critical sections, simple code | timeouts, fairness, blocking I/O inside, complex protocols | sequence numbers, single-value state machines, lock-free updates | hot counters written by many threads (metrics) |

Rules: keep critical sections short; never call remote services while holding a lock; always unlock in
`finally`; acquire multiple locks in a global order (e.g. by account id) to avoid deadlock in transfers.

## 6. ConcurrentHashMap

- Every single operation is thread-safe; **combinations are not**. `if (!m.containsKey(k)) m.put(k, v)` and `m.put(k, m.get(k) + 1)` are races.
- Atomic per-key operations: `putIfAbsent`, `computeIfAbsent`, `computeIfPresent`, `compute`, `merge`, `remove(k, v)`, `replace(k, old, new)`.
- The remapping function runs while that bin is locked: keep it short, no I/O, and never modify the same map inside it.
- No null keys or values (null would be ambiguous with "absent").
- Iteration is weakly consistent (no `ConcurrentModificationException`, may or may not see concurrent updates). `size()` is an estimate under concurrency.
- Hot counters per key: `ConcurrentHashMap<String, LongAdder>` with `computeIfAbsent(k, x -> new LongAdder()).increment()`.

## 7. The reservation race (the example to tell in the interview)

Before order-service routes a BUY, portfolio-service reserves cash. Two concurrent orders of 200 against 300 available:

```mermaid
sequenceDiagram
    participant T1 as Thread A (order O-1, 200)
    participant Acc as account.available = 300
    participant T2 as Thread B (order O-2, 200)
    T1->>Acc: read available (300) >= 200? yes
    T2->>Acc: read available (300) >= 200? yes
    T1->>Acc: available = 300 - 200 = 100
    T2->>Acc: available = 100 - 200 = -100
    Note over Acc: Both accepted. Customer spent 400 with 300. Overdraft.
```

[BalanceReservationDemo](snippets/src/main/java/com/acme/invest/syntax/concurrency/BalanceReservationDemo.java) forces this
interleaving with a `CyclicBarrier` (so it reproduces every time) and prints `available -100.00`, then shows four fixes,
each stress-tested with 1,000 concurrent reservations of 10.00 against 5,000.00 (exactly 500 must succeed):

| Fix | How | Trade-off |
|---|---|---|
| `synchronized` | check and act in one synchronized method; reads synchronized too | simplest; one lock per account object; pins virtual threads on 21 if you block inside |
| `ReentrantLock` | `tryLock(timeout)` + `finally unlock` | can fail fast instead of queueing forever; more code |
| CAS loop | `AtomicReference<BigDecimal>`: read, check, `compareAndSet`, retry on conflict | lock-free; retries under heavy contention; works because `BigDecimal` is immutable |
| `ConcurrentHashMap.compute` | per-account atomic update in a ledger map | many accounts in parallel, contention only per key |

**The senior answer**: all four only protect one JVM. With several instances of portfolio-service, the invariant
must live in the store:

```sql
UPDATE cash_balance
   SET available = available - :amount, version = version + 1
 WHERE account_id = :accountId AND currency = :ccy AND available >= :amount;   -- 0 rows updated = insufficient funds
```

or optimistic locking with a `version` column, or a DynamoDB `ConditionExpression` (`available >= :amount`),
plus an idempotency key per order so a retried Kafka message doesn't reserve twice.

## 8. Counters ([AtomicsAndCountersDemo](snippets/src/main/java/com/acme/invest/syntax/concurrency/AtomicsAndCountersDemo.java))

| Version | Correct? | Why |
|---|---|---|
| `count++` on a plain field | no | read-add-write interleaves: lost updates |
| `volatile int` + `++` | no | visibility only |
| `synchronized` increment | yes | mutual exclusion; contended lock is slow |
| `AtomicLong.incrementAndGet()` | yes | CAS on one location; contended CAS retries |
| `LongAdder.increment()` | yes | striped cells, low contention; `sum()` not an atomic snapshot |
| `chm.merge(k, 1L, Long::sum)` | yes | atomic per key |

Also: `accumulateAndGet(x, Math::max)` for an atomic high-water mark, `updateAndGet(f)` for arbitrary functions (must be side-effect free: it may run several times).

## 9. Interview questions

1. **What is a race condition? Give one from a broker.** Correctness depends on thread interleaving. Two orders reserving the same cash with check-then-act; two fills updating a position with read-modify-write.
2. **Does `volatile` make `counter++` safe?** No. It guarantees visibility and ordering, not atomicity of read-modify-write. Use `AtomicLong`/`LongAdder` or a lock.
3. **`synchronized` vs `ReentrantLock`?** Same mutual exclusion and memory semantics. `ReentrantLock` adds `tryLock` with timeout, interruptible waits, fairness, multiple conditions; costs explicit unlock in `finally`. On Java 21 it also avoids virtual-thread pinning when blocking inside.
4. **`AtomicLong` vs `LongAdder`?** `AtomicLong` when you need the exact current value back (sequence numbers). `LongAdder` for write-heavy counters read rarely (metrics): it spreads contention over cells.
5. **Is `ConcurrentHashMap` enough to make a check-then-act safe?** Only if the whole compound action is one atomic method (`compute`, `merge`, `putIfAbsent`). Separate `get` and `put` calls race.
6. **What does `thenCompose` do that `thenApply` doesn't?** Flattens: when the function returns a `CompletableFuture`, `thenApply` gives `CF<CF<T>>`, `thenCompose` gives `CF<T>`.
7. **Why pass an executor to `supplyAsync`?** The default is the shared common pool sized for CPU work. Blocking I/O there starves parallel streams and other async code across the JVM.
8. **What happens to an exception thrown inside `supplyAsync`?** The future completes exceptionally with a `CompletionException` wrapping it. `join` rethrows that; `get` throws `ExecutionException`; `exceptionally`/`handle` can recover.
9. **When do virtual threads help and when don't they?** They help when many tasks spend most of their time blocked on I/O. They don't speed CPU-bound work and don't remove the need to limit load on downstream systems.
10. **What is pinning?** On Java 21 a virtual thread that blocks inside `synchronized` or a native call cannot unmount, so it holds its carrier thread. Fixed for `synchronized` in JDK 24 (JEP 491).
11. **How do you prevent deadlock in a transfer between two accounts?** Acquire locks in a consistent global order (e.g. lower account id first), use `tryLock` with timeout and retry, or avoid in-memory locks and use a single DB transaction with ordered row locks.
12. **How do you make cash reservation safe across 3 instances of the service?** Conditional update in the database (`WHERE available >= :amount`) or optimistic locking with a version, plus idempotency keys for retries. In-memory locks only cover one JVM.
13. **What does `shutdown()` vs `shutdownNow()` do?** `shutdown` stops accepting tasks and lets queued ones finish; `shutdownNow` also interrupts running tasks and returns the queued ones. Use `awaitTermination` in between.
14. **Why is `Executors.newFixedThreadPool` risky in production?** Its queue is unbounded: under sustained overload, tasks pile up in memory until OOM, and latency grows without back-pressure. Use a bounded queue with a rejection policy.
