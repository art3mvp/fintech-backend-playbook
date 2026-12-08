# 20 · Order end-of-day batch jobs (topological sort)

| Difficulty | Pattern | Target time |
|---|---|---|
| Medium | Topological sort (Kahn) + DFS cycle detection | 25 min |

## Problem

The end-of-day run in `portfolio-service` is a set of jobs with prerequisites: positions cannot be valued before
prices, FX rates and trades are loaded, and so on. Given `job -> list of prerequisites`, return an order in which
every job runs after all its prerequisites. When several jobs are ready at the same time, run them in
alphabetical order (so the output is deterministic). A name that only appears as a prerequisite is also a job.

If no valid order exists, return the jobs that can never run (sorted) and one dependency cycle that blocks them.

```java
Plan plan(Map<String, List<String>> prerequisites)   // sealed: Ordered(jobs) | Blocked(jobs, cycle)
```

## Examples

```mermaid
graph LR
    load-prices --> value-positions
    load-fx --> value-positions
    load-trades --> value-positions
    load-trades --> reconcile-cash
    value-positions --> compute-pnl
    compute-pnl --> send-statements
```

Result: `load-fx, load-prices, load-trades, reconcile-cash, value-positions, compute-pnl, send-statements`.

Cyclic input `a:[b], b:[c], c:[a], d:[], e:[a]` → `BLOCKED [a, b, c, e]`, cycle `a -> b -> c -> a`
(`e` is blocked because it depends on the cycle; `d` is fine).

Self-dependency `x:[x]` → `BLOCKED [x]`, cycle `x -> x`.

## Constraints

- Up to 10^5 jobs and 10^6 dependency edges.

## Hints

<details><summary>Hint 1</summary>
A job is ready when all its prerequisites are done: count the unfinished prerequisites (in-degree).
</details>

<details><summary>Hint 2</summary>
Use a `PriorityQueue<String>` instead of a plain queue for the ready jobs to get the alphabetical tie-break.
</details>

<details><summary>Hint 3</summary>
If the output is shorter than the number of jobs, there is a cycle. To *show* the cycle, DFS with three colours.
</details>

## Approach

**Kahn's algorithm.** Build `dependents` (prerequisite → jobs waiting for it) and `indegree`. Seed the ready
heap with in-degree 0 jobs. Repeatedly poll a job, append it, and decrement the in-degree of its dependents,
adding those that reach 0. Duplicate edges are ignored via `Set.add`.

**Cycle report.** Jobs with in-degree still > 0 are blocked. To name a cycle, DFS from each unvisited job
following prerequisites, colouring nodes WHITE (unseen) / GREY (on the current path) / BLACK (done). Meeting a
GREY node closes a cycle: the path from that node to the end of the current path.

## Complexity

- O(V log V + E) with the heap (O(V + E) with a plain queue). O(V + E) space.
- The recursive DFS can overflow the stack for very deep chains (~10^4+ frames): mention an iterative version.

## Edge cases to say out loud

- Self-loops, duplicate edges, jobs only mentioned as prerequisites, disconnected components.

## Follow-up questions

- **Run independent jobs in parallel?** Kahn's "ready set" is exactly the set that may run concurrently. Submit
  ready jobs to an executor; on completion decrement dependents (with thread-safe counters) and submit those that
  become ready. Critical path = longest path in the DAG (DP in topological order).
- **A job fails?** Mark it failed, skip everything downstream (reachable in the dependents graph), let independent
  branches continue, and make every job idempotent so the run can be resumed.
- **Where would this live in AWS?** AWS Step Functions or a managed Airflow (MWAA) express the DAG; the algorithm
  is what they run for you.
- **Lexicographically smallest order** is what the heap gives; mention it is not required for correctness.

## Expected output of `main`

```text
Example 1: ORDER [load-fx, load-prices, load-trades, reconcile-cash, value-positions, compute-pnl, send-statements]
Example 2: BLOCKED [a, b, c, e] cycle: a -> b -> c -> a
Example 3: BLOCKED [x] cycle: x -> x
```
