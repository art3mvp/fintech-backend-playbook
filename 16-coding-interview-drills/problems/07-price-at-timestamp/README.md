# 07 · Price in force at a timestamp

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | Binary search for the floor | 15 min |

## Problem

To value a client's order at the moment it was placed, `portfolio-service` needs the last traded price at or
before a given timestamp. You get the day's ticks sorted by strictly increasing time `(epochSec, priceCents)`
and many queries `t`. For each query return the price of the last tick with `epochSec <= t`, or `NO_PRICE` if
`t` is before the first tick.

```java
OptionalLong priceAt(List<Tick> ticks, long t)   // record Tick(long epochSec, long priceCents)
```

## Examples

Ticks: `(100, 10.10) (105, 10.12) (110, 10.08) (130, 10.15)`

| t | answer |
|---|---|
| 99 | NO_PRICE |
| 100 | 10.10 (exact hit) |
| 107 | 10.12 (tick at 105) |
| 130 | 10.15 |
| 500 | 10.15 (after the last tick) |

## Constraints

- Up to 10^6 ticks and 10^5 queries; ticks are sorted and timestamps are unique.

## Hints

<details><summary>Hint 1</summary>
Linear scan per query is O(n·q) = 10^11. The input is sorted: use that.
</details>

<details><summary>Hint 2</summary>
Search for "the last index whose time is <= t". When the middle qualifies, remember it and move right.
</details>

## Approach

Classic "last true" binary search with `lo <= hi`, storing `ans = mid` whenever `ticks[mid].time <= t` and
continuing to the right. `mid = lo + (hi - lo) / 2` avoids `int` overflow on huge arrays (a well-known bug in
older JDK `binarySearch` code).

Say the library answer too: `TreeMap<Long, Long>.floorEntry(t)` is O(log n) and correct, and
`Collections.binarySearch` returns `-(insertionPoint) - 1` on a miss, from which the floor is
`insertionPoint - 1`. Interviewers usually want to see you write the loop yourself.

## Complexity

- O(log n) per query, O(1) extra space. TreeMap version: O(n log n) to build, O(log n) per query, O(n) space.

## Edge cases to say out loud

- Query before the first tick, after the last tick, exactly on a tick.
- Empty tick list: every query is `NO_PRICE`.
- Duplicate timestamps (if the constraint changes): the "last true" search naturally returns the latest one.

## Follow-up questions

- **Ticks keep arriving during the day?** Append to an `ArrayList` (time is increasing) and keep binary searching;
  or `ConcurrentSkipListMap.floorEntry` if readers and writers are concurrent.
- **Millions of instruments?** One series per instrument; in a real system this is a time-series store
  (DynamoDB with `pk=instrumentId`, `sk=timestamp` and a `Query` with `ScanIndexForward=false, Limit=1` and
  `sk <= t` gives exactly the floor).
- **Stale price?** Return the tick's timestamp as well and let the caller reject prices older than N seconds.
- **Binary search on the answer** is a different use of the same loop: see `patterns.md`.

## Expected output of `main`

```text
Example 1: t=99:NO_PRICE t=100:10.10 t=107:10.12 t=130:10.15 t=500:10.15
TreeMap agrees: true
```
