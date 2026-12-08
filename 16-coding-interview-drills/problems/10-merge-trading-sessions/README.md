# 10 · Merge trading sessions

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Intervals: sort by start + merge | 15-20 min |

## Problem

Acme Invest routes to several venues, each with its own sessions (pre-market, continuous, closing auction).
For the client app we want the times during the day when *at least one* venue is open. Sessions are given as
`[start, end]` in minutes since midnight, in any order. Merge sessions that overlap or touch (`end == start`
counts as continuous) and return them sorted, formatted `HH:MM-HH:MM`.

```java
List<Session> merge(List<Session> sessions)   // record Session(int startMin, int endMin)
```

## Examples

| Input (minutes) | Output |
|---|---|
| `[540,600] [590,720] [800,840] [720,750] [900,960] [950,955]` | `09:00-12:30, 13:20-14:00, 15:00-16:00` |
| (empty) | (empty) |
| `[480,1020] [600,660]` | `08:00-17:00` (nested) |

In the first example `[540,600]` and `[590,720]` overlap, `[720,750]` touches, and `[950,955]` is inside `[900,960]`.

## Constraints

- Up to 10^5 sessions, `0 <= start <= end <= 1440`.

## Hints

<details><summary>Hint 1</summary>
After sorting by start, can a session merge with anything other than the last merged session?
</details>

<details><summary>Hint 2</summary>
When merging take `max(last.end, current.end)` - a nested session must not shrink the merged one.
</details>

## Approach

Sort by start. Walk once: if the current start `<=` last merged end, replace the last merged session with
`[last.start, max(last.end, cur.end)]`; otherwise append. Records are immutable, so we replace instead of
mutating. `ArrayList.getLast()/removeLast()` are Java 21 `SequencedCollection` methods.

## Complexity

- O(n log n) for the sort, O(n) for the merge; O(n) output space.

## Edge cases to say out loud

- Touching intervals: `<=` merges them, `<` would not. Clarify the business rule first.
- Nested intervals (the `max`).
- Unsorted input; empty input; single session.

## Follow-up questions

- **Sessions crossing midnight (Asian venues)?** Split them into two intervals or work in UTC epoch minutes.
  Time zones and DST are the real trap: store instants in UTC, convert at the edge.
- **Insert one new session into an already merged list?** Binary search the position and merge only the neighbours:
  O(log n + overlap) instead of re-sorting.
- **Is a given minute open?** Binary search over merged starts (floor), then check `<= end`.
- **Intersection instead of union** (when are *all* venues open)? Two pointers over two sorted lists.

## Expected output of `main`

```text
Example 1: [09:00-12:30, 13:20-14:00, 15:00-16:00]
Example 2: []
Example 3: [08:00-17:00]
```
