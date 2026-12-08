# 18 · Per-account sliding-window rate limiter

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Design: sliding log per key; token bucket alternative | 25 min |

## Problem

To protect `order-service` from runaway clients, each account may place at most **N** order requests in any
rolling window of **W** milliseconds. Implement `tryAcquire(accountId, nowMs)`: return `true` and record the
request if allowed, `false` otherwise. Denied requests are not recorded. A request at `now` counts the accepted
requests with timestamps in `(now - W, now]`. Different accounts are independent, and the method is called
from many threads.

```java
boolean tryAcquire(String accountId, long nowMs)
```

## Examples

N = 3, W = 1000 ms:

| call | result | why |
|---|---|---|
| A @ 0 | true | 1st |
| A @ 100 | true | 2nd |
| A @ 200 | true | 3rd |
| A @ 300 | false | 3 in (−700, 300] |
| B @ 300 | true | other account |
| A @ 1000 | true | request @0 left the window (0 <= 1000 − 1000) |
| A @ 1050 | false | 100, 200, 1000 still inside |
| A @ 1100 | true | 100 left the window |

Token bucket (capacity 2, refill 1 token/s) at `0, 0, 0, 500, 1000, 3000, 3000` →
`true true false false true true true`.

Concurrency check: 1000 virtual threads call `tryAcquire("HOT", 5000)` with N = 100 → exactly 100 allowed.

## Constraints

- Up to 10^5 active accounts, N up to 1000, many concurrent callers.

## Hints

<details><summary>Hint 1</summary>
Per account, keep the timestamps of accepted requests in a queue; old ones fall off the front.
</details>

<details><summary>Hint 2</summary>
Check-then-act ("size < N, then add") must be atomic per account. Lock the account's queue, not the whole limiter.
</details>

## Approach

**Sliding log:** `ConcurrentHashMap<String, ArrayDeque<Long>>`; `computeIfAbsent` creates the deque atomically;
`synchronized (deque)` makes evict + check + add atomic for that account only.

**Token bucket:** tokens refill continuously up to a capacity; each request takes one. O(1) memory per account
and allows bursts up to the capacity. The integer trick: store milli-tokens so `elapsedMs * ratePerSecond` is
exactly the number of milli-tokens to add - no floating point.

| Algorithm | Memory per key | Exactness | Bursts |
|---|---|---|---|
| Fixed window counter | O(1) | allows 2N at window edges | yes, at edges |
| Sliding log | O(N) | exact | no |
| Sliding window counter (2 buckets, weighted) | O(1) | approximate | smoothed |
| Token bucket | O(1) | exact for its model | up to capacity |

## Complexity

- Sliding log: amortised O(1) per call, O(N) memory per account. Token bucket: O(1) and O(1).

## Edge cases to say out loud

- Boundary of the window (`<=` on eviction).
- Clock going backwards: `Math.max(0, elapsed)` in the bucket; use a monotonic clock (`System.nanoTime()`) for
  measuring intervals in a single process.
- Idle accounts keep their deque forever: evict idle keys (a scheduled sweep or Caffeine with `expireAfterAccess`).

## Follow-up questions

- **Several instances behind a load balancer?** Local limiters allow N × instances. Use a shared store: Redis
  with an atomic Lua script (sorted set for the log, or a hash for the bucket), or limit at the API gateway.
  Trade-off: a network hop per request vs accuracy.
- **What do you return to the client?** HTTP 429 with a `Retry-After` header.
- **Virtual threads and `synchronized`?** On JDK 21 a virtual thread blocking inside `synchronized` pins its
  carrier thread; here the critical section is tiny and does no I/O, so it is acceptable. JDK 24 removed most of
  this pinning (JEP 491). `ReentrantLock` avoids the issue on 21.
- **Different limits per client tier?** Look up N and W per account; keep the algorithm the same.

## Expected output of `main`

```text
sliding log (3 per 1000 ms): true true true false true true false true
token bucket (cap 2, 1/s):   true true false false true true true
concurrent allowed=100
```
