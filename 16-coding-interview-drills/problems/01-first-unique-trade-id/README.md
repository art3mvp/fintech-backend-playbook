# 01 · First non-repeating trade id in a stream

| Difficulty | Pattern | Target time |
|---|---|---|
| Easy | Hash map counting + queue with lazy cleanup | 15 min |

## Problem

`execution-service` publishes trade ids to a surveillance consumer. A trade id that appears more than once
means the venue re-sent the execution (a possible double booking), so the surveillance screen shows the
**oldest trade id that has been seen exactly once so far**.

Ids arrive one at a time. After each arrival, return the current oldest id with a count of exactly one, or
`"-"` if there is none.

```java
List<String> firstUniqueAfterEach(List<String> tradeIds)
```

## Examples

| Input | Output |
|---|---|
| `T1 T2 T1 T3 T2 T3` | `T1 T1 T2 T2 T3 -` |
| `A A` | `A -` |
| `X Y Z` | `X X X` |

Walk-through of example 1: after `T1` the answer is `T1`; after the second `T1` it is repeated, so the
oldest single one is `T2`; after the second `T2` it becomes `T3`; after the second `T3` nothing is unique.

## Constraints

- 1 ≤ number of ids ≤ 10^6
- Ids are non-empty strings up to 32 characters.
- The query happens after every arrival, so O(n) per query (rescanning) is too slow: aim for amortised O(1).

## Hints

<details><summary>Hint 1</summary>
You need two facts per id: how many times it has been seen, and when it first arrived.
</details>

<details><summary>Hint 2</summary>
Keep a queue of ids in first-arrival order. An id at the head of the queue that has become repeated is
useless forever, so it can be thrown away the moment you look at it.
</details>

<details><summary>Hint 3</summary>
Every id enters the queue once and leaves it at most once: that is what makes it amortised O(1).
</details>

## Approach

1. `HashMap<String, Integer> counts` - `merge(id, 1, Integer::sum)` both increments and tells you whether
   this is the first sighting (the returned value is 1).
2. `ArrayDeque<String> candidates` - push an id only on its first sighting.
3. To answer: pop from the head while the head's count is greater than 1; the new head (if any) is the answer.

Alternative: a `LinkedHashMap<String, Integer>` in insertion order, removing an id when it repeats and
remembering it in a `Set<String> repeated`. Same complexity, and the answer is the first key. The deque
version is easier to explain and does not need the second set.

## Complexity

- Time: O(1) amortised per arrival and per query; O(n) total.
- Space: O(d) where d is the number of distinct ids.

## Edge cases to say out loud

- Every id repeated: answer `"-"` (the example 2 pattern).
- An id appearing three times: the count goes 1 → 2 → 3; it was pushed only once, so no duplicates in the queue.
- Empty input: empty output.

## Follow-up questions

- **The stream is unbounded. Memory?** The count map grows forever. Bound it by time: only consider trades in
  the last N minutes (combine with the eviction queue of problem 02), or partition by trading day.
- **Several consumers in parallel?** Partition the Kafka topic `executions.v1` by trade id (key = tradeId), so all
  copies of one id land on the same partition and the same consumer instance; each instance keeps its own state.
- **Make it thread-safe?** The simplest correct option is one lock around `accept` + `firstUnique`, because the two
  structures must change together. A `ConcurrentHashMap` alone does not make the pair atomic.
- **What if you must report the duplicates, not the unique ones?** The same `merge` return value tells you the
  exact moment the count becomes 2: emit an alert there.

## Expected output of `main`

```text
Example 1: T1 T1 T2 T2 T3 -
Example 2: A -
Example 3: X X X
```
