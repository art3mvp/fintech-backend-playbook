# Mock interviews (with a timer)

Three full sessions. Run each one with a real timer, a blank HackerRank-style editor (no autocomplete, no AI),
and a recording of yourself talking (phone voice memo is enough). If a friend can play the interviewer, give them
this file and keep the problem folders closed. Otherwise read only the "Statement given to the candidate" part,
solve, and read the interviewer script afterwards.

After each session, fill in the scorecard at the end honestly and write down the **one** thing to fix next time.

---

## Mock 1 - Matching engine (60 minutes)

### Timeline

| Minute | Phase | What the interviewer expects |
|---|---|---|
| 0-5 | Clarify | Questions about order types, priority, trade price, partial fills |
| 5-10 | Examples + plan | A hand-worked example, the two-heap idea, complexity stated |
| 10-35 | Code | Limit orders with partial fills first, then market, then cancel |
| 35-42 | Test | Walk through the example, edge cases |
| 42-60 | Production follow-ups | Scale, concurrency, persistence, idempotency |

### Statement given to the candidate

> We run a small internal crossing engine for one instrument. Implement `submitLimit(id, side, qty, price)` and
> `cancel(id)`. Incoming orders match against the opposite side with price-time priority; trades happen at the
> resting order's price; remainders rest in the book. Return the trades produced by each call.

### Clarifying questions you should ask (and the answers)

| Question | Answer |
|---|---|
| Price representation? | Integer ticks / cents. |
| Same price: who goes first? | Earliest order. |
| Trade price? | The resting order's price. |
| Market orders? | Not at first; added later as a follow-up. |
| Self-trade prevention? | Not required. |
| Duplicate ids? | Reject. |
| Output format? | List of `(buyId, sellId, qty, price)` per call. |

### Interviewer script during coding

- At ~15 min, if the candidate is designing price levels with a `TreeMap<Long, Deque<Order>>`: "That works - why
  did you choose it over heaps?" (Both are fine; the answer should mention cancel cost and depth snapshots.)
- At ~25 min: "How does cancel work with your structure? What is its complexity?" Expect lazy deletion with a map,
  or `TreeMap` level removal.
- At ~30 min, if done: "Add market orders. What happens to the unfilled remainder?"

Reference solution: [problem 24](problems/24-order-book-matching-engine/).

### Production follow-ups (with the answers you should give)

1. **Scale: 50 000 orders per second across 5 000 instruments.**
   Partition by instrument: one single-threaded matcher per instrument (or per group of instruments), fed from a
   Kafka topic keyed by instrument so ordering per instrument is guaranteed. Throughput scales with partitions;
   one instrument's throughput is bounded by one core, which is plenty for retail flow.
2. **Concurrency: why not lock the book and use many threads?**
   Matching is sequential by definition (priority depends on arrival order). Locks add contention and
   non-determinism. Single writer + queue gives determinism, which is what auditors and replay need.
3. **Persistence: the process crashes. What is lost?**
   Event-source the inbound commands (the Kafka topic itself is the log) and the outbound trades. On restart,
   rebuild the book from the latest snapshot + replay of commands after the snapshot offset. Commit the consumer
   offset only after trades are durably published (or use Kafka transactions to make "consume - produce" atomic).
4. **Idempotency: the gateway retries a `submitLimit`.**
   The order id (client order id + account) is the idempotency key: a second submission with the same id is
   rejected as a duplicate (or returns the original acknowledgement). Downstream, `executions.v1` consumers dedupe
   by `tradeId`, which must be deterministic (e.g. instrument + sequence number), so a replay produces the same ids.
5. **Observability:** latency histogram per command type, book depth gauges, number of resting orders, lag of the
   inbound partition, and an alert on crossed books (best bid ≥ best ask after a command = bug).

---

## Mock 2 - Rate limiter and idempotent order API (45 minutes)

### Timeline

| Minute | Phase |
|---|---|
| 0-4 | Clarify |
| 4-8 | Plan, complexity |
| 8-25 | Code part A: per-account sliding-window limiter |
| 25-35 | Code part B: idempotency filter in front of `placeOrder` |
| 35-45 | Production follow-ups |

### Statement given to the candidate

> **Part A.** Implement `boolean tryAcquire(String accountId, long nowMs)`: each account may place at most N orders
> in any rolling window of W ms. It is called concurrently.
>
> **Part B.** Wrap `placeOrder(request)` so that a request carrying an `Idempotency-Key` seen in the last 24 hours
> returns the original response instead of placing a second order.

### Clarifying questions you should ask (and the answers)

| Question | Answer |
|---|---|
| Do denied requests count towards the limit? | No. |
| Window boundaries? | `(now - W, now]`. |
| Exact or approximate limiting? | Exact for part A. |
| Is a duplicate with a different body possible? | Yes - it must be rejected. |
| Single instance or many? | Start with one, then discuss many. |

### Interviewer script during coding

- "Show me where two threads could break your limiter." (Check-then-act between size check and insert;
  answer: per-key lock or atomic compute.)
- "Your map grows forever. Fix it." (Evict idle keys / TTL.)
- For part B: "What do you store per key?" (Request hash, status, response, created-at.)
- "What if the first request is still running when the retry arrives?" (Status `IN_PROGRESS` → return 409 or
  wait briefly; never run it twice.)

Reference solutions: [problem 18](problems/18-sliding-window-rate-limiter/) and
[problem 02](problems/02-idempotent-request-filter/).

### Production follow-ups (with the answers you should give)

1. **Scale: 20 instances of `order-service` behind a load balancer.**
   Local limiters let through N × 20. Options: limit at the API gateway; or a shared counter in Redis with an
   atomic script; or route each account to the same instance (consistent hashing) and accept rebalancing
   imprecision. Trade-off: accuracy vs an extra network hop on every order.
2. **Concurrency inside one instance:** per-account lock (or `ConcurrentHashMap.compute`), never a global lock.
   Prefer `ReentrantLock` over `synchronized` around blocking I/O on JDK 21 virtual threads (pinning).
3. **Persistence of idempotency keys:** a table with the key as primary key and a TTL. DynamoDB: conditional
   `PutItem` with `attribute_not_exists` + TTL attribute (TTL deletion is asynchronous, so also check the
   timestamp on read; check the current DynamoDB docs for how quickly expired items are removed). Aurora/Postgres:
   unique constraint + `INSERT ... ON CONFLICT DO NOTHING`, and a cleanup job.
4. **Idempotency end to end:** the idempotency record and the order must be written atomically (same transaction),
   or the order creation must itself be idempotent (deterministic order id derived from the key). Publishing to
   `orders.v1` uses the outbox pattern so a crash after commit does not lose or duplicate the event.
5. **What does the client see?** 429 with `Retry-After` for rate limiting; for replays the original status code and
   body, and a header indicating it is a replay if the API contract allows.

---

## Mock 3 - Positions and P&L from executions (60 minutes)

### Timeline

| Minute | Phase |
|---|---|
| 0-5 | Clarify |
| 5-10 | Examples by hand |
| 10-35 | Code: average-cost positions, then FIFO realised P&L |
| 35-42 | Test with a partial lot and a full close |
| 42-60 | Production follow-ups |

### Statement given to the candidate

> `portfolio-service` consumes fills `(executionId, accountId, instrumentId, side, qty, price)`. Maintain positions
> per account and instrument, with average cost. Then add realised P&L under FIFO. Reject sells larger than the
> position.

### Clarifying questions you should ask (and the answers)

| Question | Answer |
|---|---|
| Money type and rounding? | `BigDecimal`, prices 2 decimals, average cost 4 decimals, `HALF_EVEN`. |
| Short selling? | Not allowed. |
| Fees? | Ignore at first. |
| Can fills be duplicated? | Yes (at-least-once delivery) - handle it. |
| Ordering guaranteed? | Per account, yes. |

### Interviewer script during coding

- "Why `BigDecimal` and not `double`?" (Exact decimal representation; `0.1 + 0.2 != 0.3` in binary floating point.)
- "Show me `equals` vs `compareTo` on `BigDecimal`." (Scale-sensitive vs value comparison.)
- "Where do you deduplicate by `executionId`?" (Before applying; store processed ids.)
- When FIFO is written: "Sell 120 when lots are 100@10 and 50@12 - walk me through the deque."

Reference solutions: [problem 15](problems/15-positions-average-cost/) and [problem 16](problems/16-fifo-lot-pnl/).

### Production follow-ups (with the answers you should give)

1. **Scale: 2 million accounts, bursts at market open.** Partition `executions.v1` by `accountId`; consumer instances
   own disjoint partitions, so updates to one account are sequential and need no locks. Scale consumers up to the
   number of partitions; choose the partition count with future growth in mind (increasing it later remaps keys).
2. **Concurrency:** within a partition, processing is sequential. If you parallelise inside a consumer, keep
   per-account ordering (a queue per account key, or a key-ordered executor).
3. **Persistence:** store positions and processed `executionId`s in the same transaction (DynamoDB
   `TransactWriteItems` with a condition that the execution id does not exist; or one Aurora transaction). Commit
   the Kafka offset after the database commit; a crash in between causes a redelivery that the dedupe absorbs.
4. **Idempotency:** dedupe by `executionId`, not by content - two genuine fills can have identical content.
5. **Rebuild / audit:** positions are derivable from the full fill history: keep the history, and be able to
   recompute a position from scratch and compare (a nightly reconciliation, problem 05).
6. **Publishing:** after updating, publish to `positions.v1` via an outbox so downstream (valuation, notifications)
   sees every change exactly once from the database's point of view.

---

## Scorecard (fill in after every mock)

Score 1-4 per dimension (1 = missing, 2 = weak, 3 = solid, 4 = strong).

| Dimension | What "4" looks like | Score |
|---|---|---|
| Communication | Restated, asked 3-5 sharp questions, narrated decisions, never silent > 60 s | |
| Problem solving | Brute force stated, then a justified optimisation | |
| Correctness | Works on examples and on edge cases found by the candidate | |
| Complexity | Time and space stated correctly without being asked | |
| Code quality | Small methods, clear names, records/enums, no dead code | |
| Testing | Walked through examples line by line, proposed edge-case tests | |
| Production thinking | Concrete answers on scale, concurrency, persistence, idempotency | |
| Time management | Working solution by ~70% of the time | |

One thing to fix next time: ______________________
