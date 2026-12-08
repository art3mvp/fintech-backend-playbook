# 09 · Top K most traded instruments

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Hash map aggregation + bounded min-heap (top-K) | 20 min |

## Problem

The Acme Invest app shows "most traded today". Given the day's trades `(instrumentId, quantity)`, return the
`k` instruments with the largest total traded quantity, best first. Ties are broken by instrument id
alphabetically. If there are fewer than `k` instruments, return all of them.

```java
List<Volume> topK(List<Trade> trades, int k)   // record Volume(String instrumentId, long total)
```

## Examples

Trades: `AAPL 100, MSFT 50, TSLA 300, AAPL 250, MSFT 400, NVDA 120, TSLA 50, NVDA 230`
Totals: `MSFT 450, AAPL 350, NVDA 350, TSLA 350`

| k | result |
|---|---|
| 2 | `[MSFT=450, AAPL=350]` |
| 3 | `[MSFT=450, AAPL=350, NVDA=350]` |
| 10 | `[MSFT=450, AAPL=350, NVDA=350, TSLA=350]` |

## Constraints

- n trades up to 10^7, m distinct instruments up to 10^5, 0 ≤ k ≤ m (or larger).

## Hints

<details><summary>Hint 1</summary>
Two steps: aggregate per instrument, then select the best k.
</details>

<details><summary>Hint 2</summary>
To keep the k best you need quick access to the *worst* of the current k: a min-heap ordered by the ranking.
</details>

<details><summary>Hint 3</summary>
Write the ranking comparator once and use `reversed()` for the heap; that keeps tie-breaking consistent.
</details>

## Approach

1. `groupingBy(Trade::instrumentId, summingLong(Trade::quantity))`.
2. Offer every `(id, total)` to a `PriorityQueue` ordered by `RANKING.reversed()` (worst at the head); when the size
   exceeds k, `poll()`.
3. Sort the at most k survivors with `RANKING`.

Start by saying the simple version - sort all m entries and `limit(k)`, O(m log m) - then explain the heap as
the improvement when m is large and k is small. Both are in `Solution.java` and checked against each other.

## Complexity

- Aggregation O(n). Heap selection O(m log k). Final sort O(k log k). Space O(m).
- Sorting version: O(m log m).
- Quickselect would give O(m) average, but it is harder to write correctly under time pressure.

## Edge cases to say out loud

- Ties: deterministic tie-break, otherwise tests are flaky.
- k = 0 → empty list. k > m → all instruments.
- `summingLong`, not `summingInt`: daily volumes overflow `int` quickly.

## Follow-up questions

- **Real-time top-K over a live stream of `executions.v1`?** Keep running totals in a map; the ranking changes on
  every trade, so either recompute top-K every second from the map (m log k, cheap for m = 10^5) or keep a
  `TreeSet` ordered by (total, id) and remove/re-insert the updated instrument (O(log m) per trade).
- **Sliding "last hour" top-K?** Bucket counts per minute, add the new minute, subtract the expired one.
- **Too many instruments for memory / distributed?** Partition by instrument, compute local top-K per partition,
  then merge the local lists (top-K of the union of local top-Ks is exact when partitioned by key).
- **Approximate is OK?** Count-Min Sketch + a heap ("heavy hitters"): fixed memory, small overestimation.

## Expected output of `main`

```text
k=2: [MSFT=450, AAPL=350] sortingAgrees=true
k=3: [MSFT=450, AAPL=350, NVDA=350] sortingAgrees=true
k=10: [MSFT=450, AAPL=350, NVDA=350, TSLA=350] sortingAgrees=true
```
