# 16 · Coding interview drills (HackerRank, Java 21)

## What you must be able to say

1. "Let me restate the problem and confirm the inputs, outputs and edge cases before I write any code."
2. "The brute force is O(n²); because the input is sorted / the window is contiguous / we need the best k, I can get
   it to O(n log n) or O(n) with a heap / two pointers / a hash map - here is why that is correct."
3. "I'll code the happy path in small methods, then walk through the example line by line and test the edge cases
   I listed."
4. "Time is O(...), space is O(...); the bottleneck is ...; in production I would also care about concurrency,
   persistence and idempotency."
5. "Money is `BigDecimal` or `long` minor units, never `double`; I compare amounts with `compareTo`."

---

## How to use this folder

| File | Use it for |
|---|---|
| [`patterns.md`](patterns.md) | The 15 patterns with a Java template each, how to recognise them, complexity tables, API cheat sheet |
| [`index.md`](index.md) | All 27 problems: pattern, difficulty, target time |
| [`problems/NN-name/`](problems/) | `README.md` (statement, examples, hints, approach, follow-ups) and `Solution.java` (runnable reference) |
| [`mock-interviews.md`](mock-interviews.md) | 3 timed mock sessions with production follow-ups and a scorecard |
| [`verify.sh`](verify.sh) | Compiles every `Solution.java` with JDK 21 and checks its output against the README |

Work each problem from the README only. Open `Solution.java` after you have a tested answer, or after the
target time runs out. Every problem is original and set in the Acme Invest domain (`order-service`,
`execution-service`, `portfolio-service`, `pricing-service`); the index names the classic pattern each one
practises.

---

## How a live coding round is scored

Interviewers do not grade "solved / not solved". They fill a rubric, usually with these dimensions. A clean,
well-explained O(n log n) solution with tests often beats a silent, buggy O(n) one.

| Dimension | Strong signal | Weak signal |
|---|---|---|
| **Communication** | Restates, asks focused questions, thinks out loud, explains trade-offs, takes hints well | Long silences, codes immediately, argues with hints |
| **Problem solving** | Starts from brute force, finds the bottleneck, names the pattern and *why* it applies | Jumps to a memorised solution and cannot justify it |
| **Correctness** | Handles the examples and the edge cases they found themselves | Works only on the happy path; off-by-one errors |
| **Complexity** | States time and space unprompted, knows the cost of each collection operation | Cannot say why it is O(n log n) |
| **Testing** | Traces the code with an example, proposes edge-case inputs, fixes bugs calmly | "I think it works" |
| **Code quality** | Small methods, meaningful names, records/enums, no duplicated logic | One 80-line `main`, `a`, `b`, `tmp2` |
| **Production sense** (senior roles) | Talks about concurrency, failures, idempotency, scale when asked | Treats the code as a toy |

For a Backend Engineer III role the last row matters: expect 10-15 minutes of "how would this run in production?"
at the end. Each problem README lists the follow-ups you are likely to get.

---

## The protocol: follow it out loud, every time

```mermaid
flowchart LR
    R[1. Restate<br/>and clarify] --> E[2. Examples<br/>by hand]
    E --> B[3. Brute force<br/>+ complexity]
    B --> O[4. Optimise<br/>name the pattern]
    O --> C[5. Code<br/>top-down]
    C --> T[6. Test<br/>trace + edge cases]
    T --> X[7. Complexity<br/>+ follow-ups]
    T -- bug found --> C
```

| Step | What you do | Phrases to use (in English, out loud) |
|---|---|---|
| 1. Restate | Repeat the task in your own words; ask about input size, sortedness, duplicates, negative values, empty input, output format, ties | "So, given ..., I need to return ... Can the list be empty? Are timestamps sorted? How should ties be broken?" |
| 2. Examples | Work the given example by hand; invent one small tricky example | "Let me run the example by hand to make sure I understood... and one edge case: all prices falling." |
| 3. Brute force | Describe the simplest correct approach and its cost; do not code it unless asked | "The naive way is to compare every pair, which is O(n²). With n up to 10^6 that's too slow." |
| 4. Optimise | Find the repeated work; name the pattern; argue correctness in one or two sentences | "The repeated work is rescanning the window. If I keep a running sum and evict from the head, each element enters and leaves once, so it's O(n)." |
| 5. Code | Signature first, then the main loop, then helpers; narrate the intent, not the syntax | "I'll write the main method assuming a helper `evictExpired`, then implement the helper." |
| 6. Test | Trace the example through the code with variable values; then edge cases | "Day 0, minDay is 0, best is 0... day 1, price 150 < 710 so minDay becomes 1..." |
| 7. Wrap up | Complexity, limitations, what you would add with more time | "Time O(n), space O(k). In production I'd make it thread-safe by ... and persist the keys in ..." |

**Clarifying questions that fit almost every fintech problem:** money representation and rounding; currency;
can quantities be zero or negative; are events ordered; can events be duplicated; is it single-threaded;
expected size of the input; what to do with invalid input (throw, skip, report).

---

## Time management

### 45-minute round (one problem, maybe a small extension)

| Minutes | Phase | Checkpoint |
|---|---|---|
| 0-5 | Restate, clarify, examples | You can explain the output of the example |
| 5-10 | Brute force → optimised plan, complexity | Interviewer agrees with the approach |
| 10-30 | Code | Compiles and runs the sample by minute 30 |
| 30-38 | Test and fix | Edge cases covered |
| 38-45 | Follow-ups, your questions | |

### 60-minute round (one larger problem or two smaller ones + production discussion)

| Minutes | Phase | Checkpoint |
|---|---|---|
| 0-7 | Clarify + examples | |
| 7-12 | Plan + complexity | |
| 12-40 | Code (core first, extensions later) | Core passes sample by minute 40 |
| 40-48 | Test | |
| 48-60 | Extension or production follow-ups | |

Rules:

- **Never spend more than 10 minutes without code on the screen** after the plan is agreed.
- **Core first:** limit orders before market orders before cancels; happy path before validation.
  A working subset beats a complete but broken solution.
- If at 70% of the time you have no running code, say so and simplify: "I'll drop X for now and come back to it."
- Keep 5 minutes for testing no matter what - interviewers notice when you skip it.

---

## What to do when stuck

1. **Say that you are stuck and what you are trying.** Silence is the worst signal; a narrated dead end is fine.
2. **Go back to a tiny example** (3-4 elements) and solve it by hand. Watch what you do: that is the algorithm.
3. **Run through the pattern checklist** in [`patterns.md`](patterns.md#how-to-pick-a-pattern-in-60-seconds): sorted?
   contiguous? counting? best-k? dependencies? choices that interact?
4. **Relax a constraint:** solve it without the time limit (brute force), for k = 1, or for sorted input, then
   generalise.
5. **Ask for a hint explicitly:** "I'm deciding between a heap and sorting - is the input size large enough that
   it matters?" Taking a hint well is scored positively; refusing hints is not.
6. **Bug you cannot find:** print the state at each loop iteration for the smallest failing input; check
   off-by-one boundaries, integer overflow, mutated collections, and `==` on boxed types or strings.

---

## HackerRank environment tips

- **Choose Java 21** (or the newest Java the platform offers - check the language dropdown before the interview).
  If only an older Java is available, avoid `getLast()`, record patterns and `switch` pattern matching.
- **The class is usually `Solution` (no package)**, and in "function-only" questions the platform already reads
  stdin and calls your method - do not change the provided signature. In "full program" questions you read stdin
  and write stdout yourself.
- **Output must match exactly:** spaces, line breaks, decimal format. `System.out.println` of a `BigDecimal` prints
  its scale (`10.50`); of a `double` prints `10.5`. Use `String.format` or `setScale` deliberately.
- **Run often.** Use "Run code" on the sample tests every few minutes; then add **custom input** (if the editor
  offers it) for your edge cases: empty input, one element, all equal, maximum values.
- **Hidden tests** check performance and edge cases. If a hidden test times out, your complexity is wrong (or you
  used `Scanner` on a huge input).
- **No IDE help:** no auto-import, no autocomplete, no refactoring. Know the imports (`java.util.*`,
  `java.util.stream.*`, `java.math.*`, `java.io.*`) and the API in the cheat sheet at the end of `patterns.md`.
- **Debug prints:** write them to `System.err` so they cannot break the expected stdout; check whether the platform
  shows stderr, and remove them before submitting.
- **Do not paste code** from outside the editor; many platforms record and flag it. Type everything.

### Full-program stdin/stdout template (type it from memory)

```java
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.util.StringTokenizer;

public class Solution {
    public static void main(String[] args) throws IOException {
        // BufferedReader + StringTokenizer: much faster than Scanner for 10^5+ tokens
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        PrintWriter out = new PrintWriter(System.out);          // buffered output; flush at the end
        int n = Integer.parseInt(in.readLine().trim());          // first line: number of prices
        long[] prices = new long[n];
        StringTokenizer st = new StringTokenizer(in.readLine()); // second line: n space-separated prices
        for (int i = 0; i < n; i++) prices[i] = Long.parseLong(st.nextToken());

        long best = 0, min = Long.MAX_VALUE;
        for (long p : prices) {
            min = Math.min(min, p);
            best = Math.max(best, p - min);
        }
        out.println(best);
        out.flush();                                              // forgetting this prints nothing
    }
}
```

For line-based formats (`"AAPL 100"` per line) use `in.lines().map(...)` or a loop on `readLine()` until `null`.

---

## 5-day practice plan

Each day: ~3-4 hours. Always timed, always out loud, always without AI or autocomplete. Write each solution
from a blank file. Check with `./verify.sh NN` after you finish (your output must match the README).

| Day | Focus | Problems | Also |
|---|---|---|---|
| 1 | Rebuild fluency: hash maps, one-pass scans, Java API from memory | 01, 03, 04, 05, 06, 07 | Type the stdin template and the API drill of `patterns.md` twice from memory |
| 2 | Windows, stacks, intervals, sorting | 02, 10, 11, 12, 13, 14 | Read `patterns.md` sections 2-7; explain one solution to the mirror in English |
| 3 | Heaps, design, simulation | 08, 09, 15, 16, 17, 18 | Mock 2 (45 min) in the evening; fill the scorecard |
| 4 | Graphs, union-find, DP, parsing | 19, 20, 22, 23, 25, 21 | Redo the worst problem of days 1-3; Mock 3 (60 min) |
| 5 | Hard problems + production follow-ups | 24, 26, 27 | Mock 1 (60 min); then review all "Follow-up questions" sections out loud; light day, sleep early |

Spaced repetition: anything that took more than 1.5× its target time goes on a list and is redone two days later.

---

## Common mistakes / red flags

- Coding before clarifying; discovering at minute 30 that the input was not sorted.
- Silent coding. The interviewer cannot give credit for reasoning they cannot hear.
- `double` for money; `BigDecimal.equals` for amount comparison; `new BigDecimal(0.1)`.
- `int` overflow on sums, products, `mid = (lo + hi) / 2`, and `(a, b) -> a - b` comparators.
- `Integer == Integer` outside -128..127; `String ==` instead of `equals`.
- Modifying a collection while iterating it (`ConcurrentModificationException`), or mutating a key / heap element.
- Using `java.util.Stack` or `LinkedList` as a queue when `ArrayDeque` is the right tool.
- Relying on `HashMap` iteration order in output (non-deterministic) - use `TreeMap` or sort.
- Streams everywhere, including stateful logic with index jumps; or loops everywhere when a `groupingBy` is clearer.
  Pick per case and say why.
- Not testing; or "testing" by re-reading the code instead of tracing values.
- Declaring complexity without counting the sort or the hidden O(n) of `list.remove(0)` / `contains` on a list.
- Defending a wrong approach after a hint instead of pivoting.

---

## Interview questions

1. **How do you approach a problem you have never seen?**
   Restate, clarify constraints, do small examples by hand, state a brute force with its complexity, find the
   repeated work, map it to a pattern, argue correctness, then code and test.
2. **Why is `HashMap` O(1) and when is it not?**
   Average O(1) thanks to hashing into buckets with a bounded load factor; collisions degrade a bucket, and since
   Java 8 large buckets become balanced trees, so the worst case per operation is O(log n), not O(n). Bad
   `hashCode` implementations still hurt.
3. **`TreeMap` or `HashMap`?**
   `TreeMap` when you need order or range queries (`floorKey`, `headMap`) at O(log n); `HashMap` for pure
   lookups at O(1) average.
4. **When does greedy work?**
   When a local choice can be shown never to hurt the optimum (exchange argument). Otherwise use DP or search.
   Problem 26 has a concrete counter-example.
5. **How do you recognise a DP problem?**
   Choices that interact, optimal substructure and overlapping subproblems, often "at most k", "number of ways",
   or a greedy with a counter-example. Define the state in words first.
6. **Why `ArrayDeque` over `Stack` and `LinkedList`?**
   `Stack` is a synchronized legacy `Vector`; `LinkedList` allocates a node per element and has poor locality.
   `ArrayDeque` is a resizable circular array: O(1) at both ends and cache-friendly.
7. **How do you avoid overflow?**
   Use `long` for sums and products of `int`s, `Math.addExact/multiplyExact` when inputs can be large,
   `lo + (hi - lo) / 2`, and `Integer.compare`/`Long.compare` in comparators.
8. **Why never `double` for money?**
   Binary floating point cannot represent most decimal fractions exactly, so sums drift and comparisons fail.
   Use `BigDecimal` with explicit scale and `RoundingMode`, or `long` minor units.
9. **Streams or loops?**
   Streams for transformations and aggregations (`groupingBy`, `summingLong`, `sorted().limit(k)`); loops when
   state is carried between iterations, indices jump, or early exit matters. Readability decides.
10. **How do you test without a framework in an interview?**
    Trace the example by hand through the code, then run small edge-case inputs from `main`: empty, one element,
    duplicates, extremes, the boundary of every condition. For complex outputs write a checker (problem 26).
11. **What is amortised complexity? Give an example.**
    The average cost per operation over a sequence: `ArrayList.add` is O(1) amortised despite occasional O(n)
    resizes; in a monotonic stack each element is pushed and popped once, so n operations cost O(n).
12. **How would you make your solution thread-safe?**
    Identify the invariants that span several fields, protect them with one lock (or per-key locks), avoid
    check-then-act races, keep critical sections small, and prefer confinement (one thread owns the state,
    e.g. per Kafka partition) over locking.
13. **How do you prevent deadlocks?**
    Acquire locks in a global order, or use `tryLock` with timeout, or avoid holding multiple locks (single-writer
    design). Problem 27.
14. **Your solution works in memory. How does it change with 100× the data?**
    Partition by key (account, instrument) so each partition fits on one node; stream instead of loading
    everything; push sorting/joining into the database; accept approximate answers where allowed (sketches).
15. **What is idempotency and where did it show up in these problems?**
    Applying the same request twice has the same effect as once. Idempotency keys (02), execution ids for fills
    (15), deterministic trade ids (24), transfer ids (27) - all to survive retries and at-least-once delivery.
16. **What if you cannot finish?**
    Say what is missing, keep the working part runnable, describe precisely how you would finish it and what it
    would cost. A clear plan for the last 20% is better than broken code for 100%.

---

## Explain it in 60 seconds

"In a live coding round I follow the same seven steps every time, out loud. I restate the problem and ask about
input size, ordering, duplicates and money representation. I solve a small example by hand, then state the brute
force and its complexity. I look for the repeated work and map it to a pattern - hash map, sliding window, heap,
binary search, graph traversal, union-find or DP - and I justify why it is correct. Then I code top-down in small
methods with records and clear names, using streams where they read well and loops where state is carried. I
trace the example through my code, test the edge cases I listed, and state time and space complexity. Finally, as a
backend engineer in a broker, I connect it to production: partitioning by account or instrument for scale, single
writers or ordered locks for concurrency, persistence with transactions or an outbox, and idempotency keys for
retries. And money is always `BigDecimal` or minor units, never `double`."
