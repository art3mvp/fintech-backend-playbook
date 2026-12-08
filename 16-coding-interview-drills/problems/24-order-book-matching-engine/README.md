# 24 · Order book matching engine (two heaps, price-time priority)

| Difficulty | Pattern | Target time |
|---|---|---|
| Hard | Two heaps + hash map (lazy deletion), simulation | 40-45 min |

## Problem

Build a single-instrument continuous matching engine (as used by an internaliser or a venue simulator in tests).

- `limit(id, side, qty, price)`: match against the opposite side while prices cross (a BUY crosses asks priced
  `<=` its limit, a SELL crosses bids priced `>=` its limit). Any remainder **rests** in the book.
- `market(id, side, qty)`: match against whatever is there; any remainder is **cancelled**, never rests.
- `cancel(id)`: remove a resting order; return whether it was live.
- **Price-time priority:** best price first; at the same price, the earliest order first.
- **Trade price = the resting order's price** (the aggressor may get price improvement).
- Partial fills on both sides are allowed.

Prices are in cents. Report trades as `TRADE buyId/sellId qty @ price`.

## Examples

```
S1 SELL LIMIT 100 @ 10.10 -> rests 100
S2 SELL LIMIT  50 @ 10.05 -> rests 50
S3 SELL LIMIT  70 @ 10.10 -> rests 70
B1 BUY  LIMIT  40 @ 10.00 -> rests 40                       (does not cross: best ask 10.05)
B2 BUY  LIMIT 120 @ 10.10 -> TRADE B2/S2 50 @ 10.05,         (best price first)
                             TRADE B2/S1 70 @ 10.10          (S1 before S3: time priority)
CANCEL S3 -> true
CANCEL S9 -> false
B3 BUY MARKET 50          -> TRADE B3/S1 30 @ 10.10, cancelled 20   (S3 was cancelled: no more asks)
S4 SELL LIMIT 60 @ 9.95   -> TRADE B1/S4 40 @ 10.00, rests 20       (executes at B1's price, better than 9.95)
BOOK bids=[] asks=[S4 20@9.95]
```

```mermaid
sequenceDiagram
    participant In as Incoming B2 BUY 120 @ 10.10
    participant Asks as Ask heap (min price, then seq)
    In->>Asks: peek best ask = S2 50 @ 10.05 (crosses)
    Asks-->>In: fill 50 @ 10.05, S2 done -> poll
    In->>Asks: peek best ask = S1 100 @ 10.10 (crosses)
    Asks-->>In: fill 70 @ 10.10, S1 keeps 30
    Note over In: remaining 0 -> nothing rests
```

## Constraints

- Up to 10^6 operations; prices and quantities positive.

## Hints

<details><summary>Hint 1</summary>
You need the best bid (max) and best ask (min) quickly, with ties by arrival: two `PriorityQueue`s with
comparators on (price, sequence number).
</details>

<details><summary>Hint 2</summary>
Removing an arbitrary element from a `PriorityQueue` is O(n). Instead mark it cancelled and skip it when it
reaches the top ("lazy deletion").
</details>

<details><summary>Hint 3</summary>
Write the match loop once and parametrise by side; only the "crosses" test and the trade's buy/sell order differ.
</details>

## Approach

- `Order` is a small mutable class (remaining quantity changes; fields used by the comparator never change).
- Bids: `comparingLong(price).reversed().thenComparingLong(seq)`; asks: `comparingLong(price).thenComparingLong(seq)`.
- `Map<String, Order> live` for cancel; `cancel` sets a flag, `peekLive` pops cancelled heads.
- Match loop: while the incoming order has quantity and the best live opposite order crosses: trade
  `min(remaining)` at the resting price, decrement both, pop the resting order when it reaches 0.
- After the loop: LIMIT remainder rests; MARKET remainder is reported as cancelled.

## Complexity

- Each insert/pop O(log n); each fill either completes a resting order (popped once in its lifetime) or completes
  the incoming one, so matching is O((t + 1) log n) for t trades. Cancel O(1) amortised (the pop happens later).
- Space O(resting orders + cancelled-but-not-yet-popped orders).

## Edge cases to say out loud

- Equal prices on both sides cross (`>=` / `<=`).
- An order fully filled on arrival never enters the book or the `live` map.
- Duplicate order ids are rejected.
- Cancelled orders must not appear in snapshots or matches.

## Follow-up questions

- **Why not a `TreeMap<price, Deque<Order>>`?** It is the more realistic design: price levels with FIFO queues,
  O(log levels) to find the best level, O(1) at a level, cheap depth snapshots ("top 5 levels"). Heaps are
  quicker to write in 45 minutes. Real engines use arrays indexed by tick for O(1).
- **Modify (amend) an order?** Quantity down keeps priority; price change or quantity up = cancel + new (loses priority).
- **Self-trade prevention?** Before matching, if the resting order belongs to the same account, cancel the resting
  (or incoming) order according to the policy.
- **Concurrency?** A matching engine is deliberately **single-threaded per instrument**: put incoming commands on
  a queue (a Kafka partition keyed by instrument, or an in-memory ring buffer) and let one thread apply them in
  sequence. Determinism beats locks.
- **Persistence/recovery?** Event-source the commands (or the resulting events) to a log; rebuild the book by
  replaying, with periodic snapshots. Trades go to `executions.v1` with an idempotent producer.
- **Memory growth with lazy deletion?** If cancels dominate, periodically rebuild the heaps without cancelled orders.

## Expected output of `main`

```text
S1 SELL LIMIT 100 @ 10.10 -> rests 100
S2 SELL LIMIT 50 @ 10.05 -> rests 50
S3 SELL LIMIT 70 @ 10.10 -> rests 70
B1 BUY LIMIT 40 @ 10.00 -> rests 40
B2 BUY LIMIT 120 @ 10.10 -> TRADE B2/S2 50 @ 10.05, TRADE B2/S1 70 @ 10.10
CANCEL S3 -> true
CANCEL S9 -> false
B3 BUY MARKET 50 -> TRADE B3/S1 30 @ 10.10, cancelled 20
S4 SELL LIMIT 60 @ 9.95 -> TRADE B1/S4 40 @ 10.00, rests 20
BOOK bids=[] asks=[S4 20@9.95]
```
