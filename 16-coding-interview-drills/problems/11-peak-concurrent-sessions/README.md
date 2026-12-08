# 11 · Peak concurrent streaming sessions

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Sweep line over +1/-1 events; min-heap of end times | 20 min |

## Problem

Each logged-in client opens one real-time price stream. To size the streaming fleet we need the maximum number
of sessions open at the same time and the earliest moment that maximum is reached. Sessions are half-open
`[login, logout)`: a session ending at `t` does not overlap one starting at `t`.

```java
Peak peakBySweep(List<Session> sessions)   // record Peak(int concurrent, int at)
```

## Examples

| Sessions | Peak |
|---|---|
| `[0,30) [5,10) [15,20) [10,25) [12,14)` | 3 at t=12 |
| `[1,2) [2,3) [3,4)` | 1 at t=1 (touching does not overlap) |
| `[0,10) [0,10) [0,10)` | 3 at t=0 |
| (none) | 0 |

## Constraints

- Up to 10^6 sessions, timestamps fit in `int`.

## Hints

<details><summary>Hint 1</summary>
Only logins and logouts change the count. Turn each session into two events.
</details>

<details><summary>Hint 2</summary>
At equal times, which event must come first so that touching sessions do not count as overlapping?
</details>

## Approach

**Sweep line.** Create events `(login, +1)` and `(logout, -1)`, sort by time then by delta (`-1` first,
because the interval is half-open), and keep a running sum. The maximum of the running sum is the answer;
record the time when it first increases to a new maximum.

**Heap alternative (meeting rooms).** Sort sessions by login; keep a min-heap of logout times of active sessions;
before adding a session, pop every logout `<=` its login. The heap size after each insert is the current
concurrency. `Solution.java` checks both agree.

## Complexity

- O(n log n) time for sorting, O(n) space.
- If times are small integers (minutes of a day), a counting array of size 1441 plus a prefix sum gives O(n + T).

## Edge cases to say out loud

- Equal login and logout times (the ordering rule).
- Duplicate sessions.
- Zero-length sessions `[t, t)`: with `-1` first they never count. Mention it.

## Follow-up questions

- **Live, not offline?** Maintain an `AtomicInteger` of open streams, increment on connect, decrement on
  disconnect, and export it as a gauge metric; the peak is a metric query (`max_over_time`).
- **Which sessions overlap at the peak?** Re-sweep and collect the active set at that time.
- **Capacity planning:** the peak per instance is what matters for sticky WebSocket connections; mention
  headroom for reconnect storms after a deploy.
- **Prefix sums link:** the counting-array version *is* a difference array + prefix sum (see `patterns.md`).

## Expected output of `main`

```text
Example 1: peak=3 at t=12 heapAgrees=true
Example 2: peak=1 at t=1 heapAgrees=true
Example 3: peak=3 at t=0 heapAgrees=true
Example 4: peak=0 heapAgrees=true
```
