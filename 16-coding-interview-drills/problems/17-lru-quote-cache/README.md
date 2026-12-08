# 17 · LRU cache for quotes

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Design: hash map + doubly linked list | 25-30 min |

## Problem

`pricing-service` keeps the latest quote of the most recently used instruments in memory. Implement a cache
with a fixed capacity:

- `get(instrumentId)` returns the price (or empty) and marks the instrument as most recently used.
- `put(instrumentId, price)` inserts or updates the price and marks it as most recently used. If inserting a
  new instrument would exceed the capacity, first evict the **least recently used** one.

Both operations must be O(1).

```java
Optional<BigDecimal> get(String instrumentId)
void put(String instrumentId, BigDecimal price)
```

## Examples

Capacity 2:

```
put AAPL 189.10
put MSFT 410.00
get AAPL  -> 189.10          (AAPL is now most recent)
put TSLA 250.00              (evicts MSFT, the least recent)
get MSFT  -> MISS
put AAPL 190.00              (update counts as a use)
put NVDA 120.00              (evicts TSLA)
get TSLA  -> MISS
get AAPL  -> 190.00
get NVDA  -> 120.00
order MRU -> LRU: [NVDA, AAPL]
```

## Constraints

- Capacity 1..10^5, up to 10^6 operations.

## Hints

<details><summary>Hint 1</summary>
A map gives O(1) lookup but no order. A list gives order but O(n) lookup. Combine them.
</details>

<details><summary>Hint 2</summary>
The map stores *nodes* of a doubly linked list; moving a node to the front is O(1) when you have the node.
</details>

<details><summary>Hint 3</summary>
Two sentinel nodes (head and tail) remove all the null checks.
</details>

## Approach

- `HashMap<String, Node>` + doubly linked list with sentinels; `head.next` = MRU, `tail.prev` = LRU.
- `get`: look up, `moveToFront`. `put`: update + move, or evict `tail.prev` when full, then insert after head.
- Mention first that the JDK has it: `new LinkedHashMap<>(16, 0.75f, true)` (access order) with
  `removeEldestEntry` returning `size() > capacity`. Then build the manual one, because that is what is being
  assessed. Both are in `Solution.java` and produce identical output.

## Complexity

- O(1) per operation; O(capacity) space.

## Edge cases to say out loud

- Updating an existing key must not evict anything.
- Capacity 1.
- Evict before insert, so the map never exceeds capacity.
- Remove the evicted key from the map too (the most common bug).

## Follow-up questions

- **Thread safety?** Simplest: `synchronized` on both methods (a `get` mutates the list, so a read-write lock does
  not help). Under contention: shard by key hash into N independent LRUs, or use Caffeine (W-TinyLFU,
  concurrent, with expiry) - in production you would not hand-roll this.
- **Quotes go stale.** Add a TTL: store `insertedAt` and treat old entries as misses (`expireAfterWrite` in Caffeine).
- **Many service instances?** Each has its own cache; that is fine for quotes that are refreshed constantly
  from `prices.v1`. A shared cache (Redis/ElastiCache) adds a network hop but a single view.
- **LFU instead of LRU?** Map key → (value, freq) plus frequency → linked set of keys, and track the minimum
  frequency: still O(1).
- **Why not `java.util.LinkedList`?** You cannot get from a key to its list node in O(1), so removal is O(n).

## Expected output of `main`

```text
manual:        get AAPL=189.10 get MSFT=MISS get TSLA=MISS get AAPL=190.00 get NVDA=120.00 | MRU->LRU [NVDA, AAPL]
linkedHashMap: get AAPL=189.10 get MSFT=MISS get TSLA=MISS get AAPL=190.00 get NVDA=120.00 | MRU->LRU [NVDA, AAPL]
```
