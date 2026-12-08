# Core patterns for live coding (Java 21)

Each pattern has: **how to recognise it** (the words in the statement that should trigger it), a **Java
template** you should be able to type from memory, the **traps**, and the problems in this folder that drill it.
All templates in this file compile together as members of one class (checked with `javac --release 21`),
so they are safe to copy.

Contents: [1 Hash map](#1-hash-map-counting--grouping) · [2 Two pointers](#2-two-pointers) ·
[3 Sliding window](#3-sliding-window) · [4 Prefix sums](#4-prefix-sums-and-difference-arrays) ·
[5 Sorting + greedy](#5-sorting--greedy) · [6 Intervals](#6-intervals) ·
[7 Stack / monotonic stack](#7-stack-and-monotonic-stack) · [8 Heap / top-K](#8-heap--top-k) ·
[9 Binary search](#9-binary-search-index-and-on-the-answer) · [10 BFS / DFS](#10-bfs--dfs-on-graphs-and-grids) ·
[11 Union-find](#11-union-find) · [12 DP](#12-basic-dynamic-programming) ·
[13 Design](#13-design-problems-lru-rate-limiter) · [14 Simulation](#14-simulation-and-state-machines) ·
[15 Parsing](#15-string-parsing) · [Complexity tables](#complexity-tables) · [Java API cheat sheet](#java-api-you-must-type-without-an-ide)

---

## How to pick a pattern in 60 seconds

```mermaid
flowchart TD
    A[Read the statement] --> B{Input sorted<br/>or sortable?}
    B -- yes, search a value/boundary --> BS[Binary search]
    B -- yes, pairs/merge --> TP[Two pointers / intervals]
    A --> C{Contiguous range<br/>of an array/stream?}
    C -- fixed or rolling window --> SW[Sliding window]
    C -- many range sums --> PS[Prefix sums]
    A --> D{Need counts, lookups,<br/>duplicates, grouping?}
    D --> HM[Hash map / set]
    A --> E{Best k / repeatedly<br/>smallest or largest?}
    E --> HP[Heap]
    A --> F{Previous/next greater,<br/>nesting, undo?}
    F --> ST[Stack / monotonic stack]
    A --> G{Entities + relations,<br/>dependencies, paths?}
    G -- order --> TS[Topological sort]
    G -- connectivity --> UF[Union-find / BFS]
    G -- shortest/best path --> SP[BFS / Dijkstra / Bellman-Ford]
    A --> H{Count ways / best value<br/>with choices that interact?}
    H --> DP[Dynamic programming]
```

Input size tells you the target complexity before you think about the algorithm:

| n | Acceptable complexity | Typical pattern |
|---|---|---|
| ≤ 20 | O(2^n), O(n!) for n ≤ 10 | backtracking, bitmask DP |
| ≤ 500 | O(n³) | Floyd-Warshall, triple loop DP |
| ≤ 5 000 | O(n²) | pairwise DP, brute force over pairs |
| ≤ 10^6 | O(n log n) | sort, heap, binary search, TreeMap |
| ≤ 10^8 | O(n) | one pass, hash map, two pointers, prefix sums |
| > 10^8 | O(log n) or O(1) | math, binary search on the answer |

Rule of thumb: Java does roughly 10^8 simple operations per second; HackerRank time limits for Java are usually
a few seconds - check the problem's environment tab.

---

## 1. Hash map counting / grouping

**Recognise:** "how many times", "duplicates", "first unique", "group by", "pairs that sum to", "seen before".
**Drills:** 01, 02, 05, 06, 09, 15.

```java
static Map<String, Long> countBy(List<String> items) {
    return items.stream().collect(Collectors.groupingBy(s -> s, Collectors.counting()));
}

static Map<String, List<String>> groupByKey(List<String> items, Function<String, String> canonical) {
    // TreeMap for sorted, deterministic output
    return items.stream().collect(Collectors.groupingBy(canonical, TreeMap::new, Collectors.toList()));
}

/** Classic "two values that sum to target": one pass, remember what you have seen. */
static int[] pairWithSum(long[] amounts, long target) {
    Map<Long, Integer> seenAt = new HashMap<>();
    for (int i = 0; i < amounts.length; i++) {
        Integer j = seenAt.get(target - amounts[i]);
        if (j != null) return new int[]{j, i};
        seenAt.put(amounts[i], i);
    }
    return new int[0];
}

static void countingIdioms(Map<String, Integer> counts, String key) {
    counts.merge(key, 1, Integer::sum);                         // increment; returns the new value
    counts.computeIfAbsent("x", k -> 0);                        // lazy init
    counts.getOrDefault("missing", 0);
}
```

**Traps:** `Integer` comparison with `==` works only in the cache range -128..127 - use `equals` or unbox.
Mutable keys in a `HashMap` (never mutate a key after inserting it). Record keys give `equals/hashCode` for free.

---

## 2. Two pointers

**Recognise:** sorted input, "pair/triplet", "merge two sorted lists", "remove duplicates in place",
"compare two sorted ledgers", palindromes.
**Drills:** 05 follow-up (merge-join), 10 follow-up (intersection).

```java
/** Merge-join two sorted id lists: what is only left, only right, and in both. O(n + m), O(1) extra. */
static void mergeJoin(List<String> left, List<String> right,
                      List<String> onlyLeft, List<String> onlyRight, List<String> both) {
    int i = 0, j = 0;
    while (i < left.size() && j < right.size()) {
        int c = left.get(i).compareTo(right.get(j));
        if (c == 0) { both.add(left.get(i)); i++; j++; }
        else if (c < 0) onlyLeft.add(left.get(i++));
        else onlyRight.add(right.get(j++));
    }
    while (i < left.size()) onlyLeft.add(left.get(i++));
    while (j < right.size()) onlyRight.add(right.get(j++));
}

/** Opposite ends on a sorted array: does any pair sum to target? */
static boolean sortedPairSum(long[] sorted, long target) {
    int lo = 0, hi = sorted.length - 1;
    while (lo < hi) {
        long s = sorted[lo] + sorted[hi];
        if (s == target) return true;
        if (s < target) lo++; else hi--;
    }
    return false;
}
```

**Traps:** forgetting the tail loops after the main `while`; moving both pointers when only one should move.

---

## 3. Sliding window

**Recognise:** "contiguous", "last N trades", "in any window of W seconds", "longest/shortest subarray such that",
"moving average", "rate limit".
**Drills:** 02, 03, 13, 18.

```java
/** Variable window: longest stretch of days whose total traded volume stays <= cap (non-negative values). */
static int longestWindowWithSumAtMost(long[] volumes, long cap) {
    int best = 0, left = 0;
    long sum = 0;
    for (int right = 0; right < volumes.length; right++) {
        sum += volumes[right];                       // expand
        while (sum > cap) sum -= volumes[left++];    // shrink until valid again
        best = Math.max(best, right - left + 1);
    }
    return best;
}

/** Time-based window over a stream: keep (ts, value) in a deque, evict from the head. */
static final class TimeWindowSum {
    private final long windowMs;
    private final ArrayDeque<long[]> items = new ArrayDeque<>();   // {ts, value}
    private long sum;

    TimeWindowSum(long windowMs) { this.windowMs = windowMs; }

    long add(long ts, long value) {
        items.addLast(new long[]{ts, value});
        sum += value;
        while (items.peekFirst()[0] <= ts - windowMs) sum -= items.pollFirst()[1];
        return sum;
    }
}

/** Sliding window maximum with a monotonic deque of indices: O(n). */
static long[] windowMax(long[] a, int k) {
    long[] out = new long[Math.max(0, a.length - k + 1)];
    ArrayDeque<Integer> dq = new ArrayDeque<>();      // indices, values decreasing from head to tail
    for (int i = 0; i < a.length; i++) {
        while (!dq.isEmpty() && dq.peekFirst() <= i - k) dq.pollFirst();      // out of window
        while (!dq.isEmpty() && a[dq.peekLast()] <= a[i]) dq.pollLast();      // dominated
        dq.addLast(i);
        if (i >= k - 1) out[i - k + 1] = a[dq.peekFirst()];
    }
    return out;
}
```

**Traps:** the shrink-loop version only works when values are non-negative (sum grows monotonically); with negative
values use prefix sums + hash map. Decide and say whether the window boundary is open or closed.

---

## 4. Prefix sums and difference arrays

**Recognise:** "sum between i and j" asked many times, "number of subarrays summing to k", "apply +x to a range
many times", "how many sessions active at minute t".
**Drills:** 11 (difference array variant), 14 (running max is the same idea).

```java
static long[] prefix(long[] a) {
    long[] p = new long[a.length + 1];               // p[i] = sum of a[0..i-1]; p[0] = 0 avoids special cases
    for (int i = 0; i < a.length; i++) p[i + 1] = p[i] + a[i];
    return p;
}

static long rangeSum(long[] p, int from, int toInclusive) {
    return p[toInclusive + 1] - p[from];
}

/** Number of contiguous runs of cash flows summing exactly to k (works with negatives). O(n). */
static long countSubarraysWithSum(long[] a, long k) {
    Map<Long, Long> seen = new HashMap<>(Map.of(0L, 1L));
    long sum = 0, count = 0;
    for (long x : a) {
        sum += x;
        count += seen.getOrDefault(sum - k, 0L);
        seen.merge(sum, 1L, Long::sum);
    }
    return count;
}

/** Difference array: +1 on [start, end) for each session, then prefix sum = concurrency per minute. */
static int[] concurrencyPerMinute(int[][] sessions, int minutesInDay) {
    int[] diff = new int[minutesInDay + 1];
    for (int[] s : sessions) { diff[s[0]]++; diff[s[1]]--; }
    for (int t = 1; t <= minutesInDay; t++) diff[t] += diff[t - 1];
    return diff;
}
```

**Traps:** off-by-one (use the `n + 1` array); overflow (use `long`).

---

## 5. Sorting + greedy

**Recognise:** "minimum number of", "maximum number of non-overlapping", "allocate", "schedule", "as early as
possible". Greedy needs a one-sentence argument why the local choice is safe - say it out loud.
**Drills:** 04, 10, 21, 26 (greedy vs optimal).

```java
record Window(int start, int end) {}

/** Max number of non-overlapping maintenance windows: sort by END, take whatever fits. */
static int maxNonOverlapping(List<Window> windows) {
    int count = 0, lastEnd = Integer.MIN_VALUE;
    for (Window w : windows.stream().sorted(Comparator.comparingInt(Window::end)).toList()) {
        if (w.start() >= lastEnd) { count++; lastEnd = w.end(); }
    }
    return count;
}

static void comparatorIdioms(List<Window> ws) {
    ws.stream().sorted(Comparator.comparingInt(Window::start)
            .thenComparing(Window::end, Comparator.reverseOrder())).toList();
    int[][] pairs = {{3, 1}, {1, 2}};
    Arrays.sort(pairs, (x, y) -> Integer.compare(x[0], y[0]));    // never (x, y) -> x[0] - y[0]: overflow
}
```

**Traps:** `a - b` comparators overflow; greedy without an argument is a guess (problem 26 shows greedy failing).

---

## 6. Intervals

**Recognise:** sessions, bookings, "overlap", "merge", "free time", "how many at once".
**Drills:** 10, 11.

```java
record Span(int start, int end) {}

static List<Span> mergeSpans(List<Span> in) {
    var out = new ArrayList<Span>();
    for (Span s : in.stream().sorted(Comparator.comparingInt(Span::start)).toList()) {
        if (!out.isEmpty() && s.start() <= out.getLast().end()) {
            Span last = out.removeLast();
            out.add(new Span(last.start(), Math.max(last.end(), s.end())));
        } else {
            out.add(s);
        }
    }
    return out;
}

static boolean overlaps(Span a, Span b) {        // closed intervals
    return a.start() <= b.end() && b.start() <= a.end();
}
```

**Traps:** open vs closed ends (clarify), nested intervals (`max`), unsorted input.

---

## 7. Stack and monotonic stack

**Recognise:** "previous/next greater or smaller", "span", "until a higher price", nested brackets, undo.
**Drills:** 12; sliding-window max (section 3) is the deque cousin.

```java
/** For each day, how many days until a strictly higher close (0 if never). */
static int[] daysUntilHigher(long[] closes) {
    int[] out = new int[closes.length];
    ArrayDeque<Integer> stack = new ArrayDeque<>();   // indices with decreasing closes, waiting for an answer
    for (int i = 0; i < closes.length; i++) {
        while (!stack.isEmpty() && closes[stack.peek()] < closes[i]) {
            int j = stack.pop();
            out[j] = i - j;                           // i is the first higher close for j
        }
        stack.push(i);
    }
    return out;
}

static boolean balanced(String expr) {
    ArrayDeque<Character> st = new ArrayDeque<>();
    for (char c : expr.toCharArray()) {
        switch (c) {
            case '(', '[' -> st.push(c);
            case ')' -> { if (st.isEmpty() || st.pop() != '(') return false; }
            case ']' -> { if (st.isEmpty() || st.pop() != '[') return false; }
            default -> { }
        }
    }
    return st.isEmpty();
}
```

**Traps:** `java.util.Stack` is legacy (synchronized, extends `Vector`): use `ArrayDeque`. `ArrayDeque` rejects `null`.

---

## 8. Heap / top-K

**Recognise:** "top k", "k largest/smallest", "repeatedly take the best", "merge k sorted streams", "median of a
stream", "next event in time", order books.
**Drills:** 09, 11, 21, 24, 26.

```java
record Ranked(String id, long score) {}

/** Keep the k best: min-heap of size k (head = worst of the best). O(n log k). */
static List<Ranked> topK(Collection<Ranked> all, int k) {
    Comparator<Ranked> best = Comparator.comparingLong(Ranked::score).reversed().thenComparing(Ranked::id);
    PriorityQueue<Ranked> heap = new PriorityQueue<>(best.reversed());
    for (Ranked r : all) {
        heap.offer(r);
        if (heap.size() > k) heap.poll();
    }
    return heap.stream().sorted(best).toList();
}

/** Running median of trade prices: max-heap for the lower half, min-heap for the upper half. */
static final class RunningMedian {
    private final PriorityQueue<Long> low = new PriorityQueue<>(Comparator.reverseOrder());
    private final PriorityQueue<Long> high = new PriorityQueue<>();

    void add(long x) {
        low.offer(x);
        high.offer(low.poll());                               // move the largest of low to high
        if (high.size() > low.size()) low.offer(high.poll()); // keep low.size() >= high.size()
    }

    double median() {                                         // display only; inputs stay exact
        return low.size() > high.size() ? low.peek() : (low.peek() + high.peek()) / 2.0;
    }
}
```

**Traps:** `PriorityQueue` iteration order is **not** sorted (only `poll` order is); never mutate a field used by
the comparator while the element is inside; `remove(Object)` is O(n) - use lazy deletion.

---

## 9. Binary search (index and on the answer)

**Recognise:** sorted data + "find first/last", "price at time t"; or "minimum X such that a condition holds" where
the condition is monotonic in X ("smallest daily capacity that settles everything in D days").
**Drills:** 07.

```java
/** Last index with a[i] <= target, or -1. */
static int floorIndex(long[] a, long target) {
    int lo = 0, hi = a.length - 1, ans = -1;
    while (lo <= hi) {
        int mid = lo + (hi - lo) / 2;
        if (a[mid] <= target) { ans = mid; lo = mid + 1; } else hi = mid - 1;
    }
    return ans;
}

/** First index with a[i] >= target, or a.length (lower bound). */
static int lowerBound(long[] a, long target) {
    int lo = 0, hi = a.length;                      // half-open [lo, hi)
    while (lo < hi) {
        int mid = lo + (hi - lo) / 2;
        if (a[mid] < target) lo = mid + 1; else hi = mid;
    }
    return lo;
}

/**
 * Binary search on the answer: smallest daily settlement capacity so that all payments (processed in order,
 * a payment never split across days) finish within maxDays. feasible(c) is monotonic: more capacity never hurts.
 */
static long minDailyCapacity(long[] payments, int maxDays) {
    long lo = Arrays.stream(payments).max().orElse(0), hi = Arrays.stream(payments).sum();
    while (lo < hi) {
        long mid = lo + (hi - lo) / 2;
        if (daysNeeded(payments, mid) <= maxDays) hi = mid; else lo = mid + 1;
    }
    return lo;
}

private static int daysNeeded(long[] payments, long capacity) {
    int days = 1;
    long today = 0;
    for (long p : payments) {
        if (today + p > capacity) { days++; today = 0; }
        today += p;
    }
    return days;
}
```

**Traps:** `(lo + hi) / 2` overflow; infinite loops when `lo = mid` with `lo < hi` (use the templates above as-is);
`Arrays.binarySearch` returns `-(insertionPoint) - 1` on a miss and an arbitrary index among duplicates.

---

## 10. BFS / DFS on graphs and grids

**Recognise:** "reachable", "connected", "shortest number of hops", "dependencies", "islands", "cycle".
**Drills:** 20 (topological sort + DFS colours), 25 (BFS + Bellman-Ford), 22 (BFS alternative).

```java
static Map<String, List<String>> adjacency(List<String[]> edges) {
    Map<String, List<String>> adj = new HashMap<>();
    for (String[] e : edges) adj.computeIfAbsent(e[0], k -> new ArrayList<>()).add(e[1]);
    return adj;
}

/** Fewest hops from src to every reachable node (unweighted shortest path). */
static Map<String, Integer> bfsHops(Map<String, List<String>> adj, String src) {
    Map<String, Integer> dist = new HashMap<>(Map.of(src, 0));
    ArrayDeque<String> q = new ArrayDeque<>(List.of(src));
    while (!q.isEmpty()) {
        String u = q.poll();
        for (String v : adj.getOrDefault(u, List.of())) {
            if (!dist.containsKey(v)) {               // mark when ENQUEUING, not when polling
                dist.put(v, dist.get(u) + 1);
                q.add(v);
            }
        }
    }
    return dist;
}

/** Grid: count connected regions of '1' (4-directional), iterative to avoid stack overflow. */
static int countRegions(char[][] grid) {
    int rows = grid.length, cols = rows == 0 ? 0 : grid[0].length, regions = 0;
    int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    boolean[][] seen = new boolean[rows][cols];
    for (int r = 0; r < rows; r++) {
        for (int c = 0; c < cols; c++) {
            if (grid[r][c] != '1' || seen[r][c]) continue;
            regions++;
            ArrayDeque<int[]> stack = new ArrayDeque<>();
            stack.push(new int[]{r, c});
            seen[r][c] = true;
            while (!stack.isEmpty()) {
                int[] cell = stack.pop();
                for (int[] d : dirs) {
                    int nr = cell[0] + d[0], nc = cell[1] + d[1];
                    if (nr >= 0 && nr < rows && nc >= 0 && nc < cols && grid[nr][nc] == '1' && !seen[nr][nc]) {
                        seen[nr][nc] = true;
                        stack.push(new int[]{nr, nc});
                    }
                }
            }
        }
    }
    return regions;
}

/** Topological order (Kahn). Returns fewer nodes than exist if there is a cycle. */
static List<String> topoOrder(Map<String, List<String>> adj, Set<String> nodes) {
    Map<String, Integer> indeg = new HashMap<>();
    nodes.forEach(n -> indeg.put(n, 0));
    adj.values().forEach(vs -> vs.forEach(v -> indeg.merge(v, 1, Integer::sum)));
    ArrayDeque<String> ready = new ArrayDeque<>();
    indeg.forEach((n, d) -> { if (d == 0) ready.add(n); });
    List<String> order = new ArrayList<>();
    while (!ready.isEmpty()) {
        String u = ready.poll();
        order.add(u);
        for (String v : adj.getOrDefault(u, List.of())) if (indeg.merge(v, -1, Integer::sum) == 0) ready.add(v);
    }
    return order;
}

record Edge(String to, long cost) {}

/** Dijkstra for non-negative weights (e.g. fees in cents). O((V + E) log V). */
static Map<String, Long> dijkstra(Map<String, List<Edge>> graph, String src) {
    Map<String, Long> dist = new HashMap<>(Map.of(src, 0L));
    PriorityQueue<Map.Entry<String, Long>> pq = new PriorityQueue<>(Map.Entry.comparingByValue());
    pq.add(Map.entry(src, 0L));
    while (!pq.isEmpty()) {
        var cur = pq.poll();
        if (cur.getValue() > dist.getOrDefault(cur.getKey(), Long.MAX_VALUE)) continue;   // stale entry
        for (Edge e : graph.getOrDefault(cur.getKey(), List.of())) {
            long nd = cur.getValue() + e.cost();
            if (nd < dist.getOrDefault(e.to(), Long.MAX_VALUE)) {
                dist.put(e.to(), nd);
                pq.add(Map.entry(e.to(), nd));
            }
        }
    }
    return dist;
}
```

**Traps:** marking visited on poll instead of on enqueue (duplicates in the queue); recursion depth in Java
(default stack ≈ a few thousand to tens of thousands of frames - go iterative for big inputs); Dijkstra with
negative weights (use Bellman-Ford).

---

## 11. Union-find

**Recognise:** "are X and Y connected", "merge groups", "accounts sharing any identifier", "number of components"
while edges keep arriving.
**Drills:** 22.

```java
static final class Dsu {
    private final int[] parent, size;

    Dsu(int n) {
        parent = new int[n];
        size = new int[n];
        for (int i = 0; i < n; i++) { parent[i] = i; size[i] = 1; }
    }

    int find(int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];   // path halving
            x = parent[x];
        }
        return x;
    }

    boolean union(int a, int b) {
        int ra = find(a), rb = find(b);
        if (ra == rb) return false;          // already connected (in Kruskal: this edge would make a cycle)
        if (size[ra] < size[rb]) { int t = ra; ra = rb; rb = t; }
        parent[rb] = ra;
        size[ra] += size[rb];
        return true;
    }
}
```

**Traps:** union-find cannot delete edges; map string ids to indices first (`Map<String, Integer>`).

---

## 12. Basic dynamic programming

**Recognise:** "maximum/minimum ... with choices", "number of ways", "at most k", the greedy has a
counter-example, overlapping subproblems. Process: (1) define the state in words, (2) recurrence, (3) base cases,
(4) top-down memo, (5) bottom-up if needed, (6) compress space.
**Drills:** 23 (state machine DP); 26 (bitmask DP in the follow-up).

```java
/** Fewest notes/coins to pay an amount in cents (unbounded knapsack). -1 if impossible. */
static int minNotes(int[] denominations, int amount) {
    int[] dp = new int[amount + 1];
    Arrays.fill(dp, Integer.MAX_VALUE);
    dp[0] = 0;
    for (int a = 1; a <= amount; a++) {
        for (int d : denominations) {
            if (d <= a && dp[a - d] != Integer.MAX_VALUE) dp[a] = Math.min(dp[a], dp[a - d] + 1);
        }
    }
    return dp[amount] == Integer.MAX_VALUE ? -1 : dp[amount];
}

/** Max total value of non-adjacent days (e.g. pick audit days, no two consecutive). O(1) space. */
static long maxNonAdjacent(long[] values) {
    long take = 0, skip = 0;                          // best ending with day taken / not taken
    for (long v : values) {
        long newTake = skip + v;
        skip = Math.max(skip, take);
        take = newTake;
    }
    return Math.max(take, skip);
}

/** 0/1 knapsack: best value with budget; iterate budget DOWNWARDS so each item is used once. */
static long knapsack(int[] cost, long[] value, int budget) {
    long[] dp = new long[budget + 1];
    for (int i = 0; i < cost.length; i++) {
        for (int b = budget; b >= cost[i]; b--) dp[b] = Math.max(dp[b], dp[b - cost[i]] + value[i]);
    }
    return dp[budget];
}
```

**Traps:** `Integer.MAX_VALUE + 1` overflow in "infinity"; forgetting base cases; iterating the wrong direction in
0/1 knapsack.

---

## 13. Design problems (LRU, rate limiter)

**Recognise:** "implement a class with operations ... in O(1)". Start by listing operations and their required
complexity, choose data structures per operation, then write the invariants as comments.
**Drills:** 17 (LRU), 18 (rate limiter), 02 (idempotency), 24 (order book).

```java
/** LRU in five lines - say it exists, then write the manual version if asked (problem 17). */
static <K, V> Map<K, V> lruMap(int capacity) {
    return new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
            return size() > capacity;
        }
    };
}

/** Fixed-window counter: the simplest limiter; allows up to 2N around window edges. */
static final class FixedWindowLimiter {
    private final int max;
    private final long windowMs;
    private final Map<String, long[]> state = new ConcurrentHashMap<>();   // key -> {windowStart, count}

    FixedWindowLimiter(int max, long windowMs) { this.max = max; this.windowMs = windowMs; }

    boolean tryAcquire(String key, long nowMs) {
        long window = nowMs / windowMs;
        long[] s = state.computeIfAbsent(key, k -> new long[]{window, 0});
        synchronized (s) {
            if (s[0] != window) { s[0] = window; s[1] = 0; }
            if (s[1] >= max) return false;
            s[1]++;
            return true;
        }
    }
}
```

Design checklist to say out loud: operations + complexity, data structures, invariants, thread safety, memory
bounds/eviction, what happens on restart, how it scales to several instances.

---

## 14. Simulation and state machines

**Recognise:** "process events in order", "valid transitions", "matching", "replay a log".
**Drills:** 08, 15, 16, 24.

```java
enum State { OPEN, PARTIAL, DONE, CANCELLED }

sealed interface Command permits Fill, Cancel {}
record Fill(long qty) implements Command {}
record Cancel() implements Command {}

/** Pure transition function: easy to test, easy to replay. */
static State next(State s, Command c, long remainingAfter) {
    return switch (c) {
        case Fill f when s == State.OPEN || s == State.PARTIAL -> remainingAfter == 0 ? State.DONE : State.PARTIAL;
        case Cancel x when s == State.OPEN || s == State.PARTIAL -> State.CANCELLED;
        case Fill f -> throw new IllegalStateException("fill in " + s);
        case Cancel x -> throw new IllegalStateException("cancel in " + s);
    };
}
```

**Traps:** mutating state before validating (half-applied events); forgetting terminal states; non-deterministic
iteration (`HashMap`) in output - use `TreeMap` or sort.

---

## 15. String parsing

**Recognise:** CSV/FIX/log lines, "validate", "tokenise", "parse amounts".
**Drills:** 06, 19.

```java
record CsvOrder(String accountId, String isin, String side, long qty, BigDecimal price) {}

/** "ACC-1,US0378331005,BUY,10,189.50" -> record, or empty if invalid. Never throws on bad input. */
static Optional<CsvOrder> parseCsvLine(String line) {
    String[] f = line.split(",", -1);                 // -1 keeps trailing empty fields
    if (f.length != 5) return Optional.empty();
    try {
        long qty = Long.parseLong(f[3].strip());
        BigDecimal price = new BigDecimal(f[4].strip());
        if (qty <= 0 || price.signum() <= 0) return Optional.empty();
        if (!f[2].equals("BUY") && !f[2].equals("SELL")) return Optional.empty();
        if (!f[1].matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) return Optional.empty();   // ISIN shape only, not checksum
        return Optional.of(new CsvOrder(f[0].strip(), f[1], f[2], qty, price));
    } catch (NumberFormatException e) {
        return Optional.empty();
    }
}

static void stringIdioms(String s) {
    s.strip();                                        // Unicode-aware trim
    s.split("\\|");                                   // split takes a REGEX: escape | . $ etc.
    s.chars().filter(Character::isDigit).count();
    String.join(",", List.of("a", "b"));
    new StringBuilder().append(s).reverse().toString();
    s.toUpperCase(Locale.ROOT);                       // locale-independent case mapping
}
```

**Traps:** `split(".")` splits on every character (regex); `split` drops trailing empties; `new BigDecimal(double)`
is inexact - use the `String` constructor or `BigDecimal.valueOf`; quoted CSV fields with commas need a real
parser.

---

## Complexity tables

### Operations of the Java collections you will use

| Structure | Get/contains | Add | Remove | Ordered? | Notes |
|---|---|---|---|---|---|
| `ArrayList` | O(1) by index, O(n) contains | O(1) amortised at end | O(n) (shift) | insertion | `getLast/removeLast` (21) |
| `ArrayDeque` | O(1) ends | O(1) ends | O(1) ends | insertion | stack + queue; no nulls |
| `HashMap`/`HashSet` | O(1) avg | O(1) avg | O(1) avg | no | O(log n) worst per bucket (treeified) |
| `LinkedHashMap` | O(1) | O(1) | O(1) | insertion or access | LRU building block |
| `TreeMap`/`TreeSet` | O(log n) | O(log n) | O(log n) | sorted | `floor/ceiling/higher/lower`, `headMap/tailMap` |
| `PriorityQueue` | O(1) peek | O(log n) | O(log n) poll, O(n) remove(obj) | heap only | iteration not sorted |
| `ConcurrentHashMap` | O(1) | O(1) | O(1) | no | `compute*`/`merge` are atomic per key |

### Algorithms

| Algorithm | Time | Space |
|---|---|---|
| Sort (objects: TimSort; primitives: dual-pivot quicksort) | O(n log n) | O(n) / O(log n) |
| Binary search | O(log n) | O(1) |
| Two pointers / sliding window | O(n) | O(1)-O(k) |
| Prefix sums build / query | O(n) / O(1) | O(n) |
| Heap top-K | O(n log k) | O(k) |
| Monotonic stack/deque | O(n) amortised | O(n) |
| BFS / DFS | O(V + E) | O(V) |
| Topological sort (Kahn) | O(V + E) | O(V + E) |
| Dijkstra (binary heap) | O((V + E) log V) | O(V + E) |
| Bellman-Ford | O(V · E) | O(V) |
| Floyd-Warshall | O(V³) | O(V²) |
| Union-find (path compression + union by size) | ~O(α(n)) per op | O(n) |
| DP over n × k states | O(n · k) | O(k) with rolling arrays |
| Backtracking subsets / permutations | O(2^n) / O(n!) | O(n) |

---

## Java API you must type without an IDE

```java
static void apiDrill() {
    int[] arr = {5, 3, 1};
    Arrays.sort(arr);
    int[] copy = Arrays.copyOf(arr, arr.length);
    Arrays.fill(copy, -1);
    Integer[] boxed = {5, 3, 1};
    Arrays.sort(boxed, Collections.reverseOrder());          // reverse order needs boxed types
    List<Integer> list = new ArrayList<>(List.of(3, 1, 2));  // List.of is immutable: wrap to mutate
    Collections.sort(list);
    list.sort(Comparator.reverseOrder());
    int sum = Arrays.stream(arr).sum();
    long count = list.stream().filter(x -> x > 1).count();
    int[] back = list.stream().mapToInt(Integer::intValue).toArray();
    Map<Boolean, List<Integer>> parts = list.stream().collect(Collectors.partitioningBy(x -> x % 2 == 0));
    String csv = list.stream().map(String::valueOf).collect(Collectors.joining(","));
    TreeMap<Long, String> byTime = new TreeMap<>();
    Map.Entry<Long, String> floor = byTime.floorEntry(10L);  // null if none
    long big = Math.multiplyExact(1_000_000L, 1_000_000L);   // throws on overflow instead of wrapping
    BigDecimal money = new BigDecimal("10.05").setScale(2, RoundingMode.HALF_EVEN);
    BigDecimal ratio = BigDecimal.ONE.divide(BigDecimal.valueOf(3), 4, RoundingMode.HALF_EVEN);
    boolean same = new BigDecimal("1.0").compareTo(new BigDecimal("1.00")) == 0;   // true; equals() is false
    char c = "AAPL".charAt(0);
    int digit = '7' - '0';
    System.out.println(sum + count + back.length + parts.size() + csv + floor + big + money + ratio + same + c + digit);
}
```
