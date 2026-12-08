# Java 21 live-coding cheat sheet (read 10 minutes before)

**Setup**: pick **Java 21** in the dropdown · no `package` line · keep their `main` · add `import java.math.*; import static java.util.stream.Collectors.*;` · run the sample early and often.

## Model
```java
enum Side { BUY, SELL }
record Trade(String id, String acc, String isin, Side side, long qty, BigDecimal px) {
    Trade { if (qty <= 0) throw new IllegalArgumentException("qty"); Objects.requireNonNull(px); }
    BigDecimal notional() { return px.multiply(BigDecimal.valueOf(qty)); }
    long signedQty() { return side == Side.BUY ? qty : -qty; }
}
record Key(String acc, String isin) {}                 // composite map key: equals/hashCode for free
sealed interface Event permits Placed, Filled {}        // + records; switch without default
String s = switch (e) { case Placed p -> "..."; case Filled(var id, var q) when q == 0 -> "..."; case Filled f -> "..."; };
```

## Streams (default) — `import static java.util.stream.Collectors.*;`
```java
list.stream().filter(t -> t.side() == BUY).map(Trade::id).toList();            // unmodifiable
list.stream().map(Trade::notional).reduce(BigDecimal.ZERO, BigDecimal::add);     // money sum
list.stream().mapToLong(Trade::qty).sum();                                       // no boxing
list.stream().max(Comparator.comparing(Trade::notional));                        // Optional
list.stream().sorted(comparing(Trade::notional).reversed()).limit(3).toList();   // top N
collect(groupingBy(Trade::acc, TreeMap::new, counting()));                       // sorted counts
collect(groupingBy(t -> new Key(t.acc(), t.isin()), summingLong(Trade::signedQty)));
collect(groupingBy(Trade::acc, reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add)));
collect(groupingBy(Trade::isin, mapping(Trade::id, toList())));
collect(toMap(Trade::isin, Trade::px, (a, b) -> b, TreeMap::new));             // ALWAYS merge fn if keys repeat
collect(partitioningBy(t -> t.qty() > 100));                                     // {false=..., true=...}
collect(teeing(reducing(ZERO, Trade::notional, BigDecimal::add), summingLong(Trade::qty),
               (n, q) -> n.divide(BigDecimal.valueOf(q), 4, RoundingMode.HALF_EVEN)));   // VWAP
collect(joining(",", "[", "]"));   collect(collectingAndThen(toList(), List::copyOf));
map.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey);
IntStream.range(0, n).filter(i -> a[i] > x).findFirst();                         // index work
Stream.iterate(seed, s -> cond, s -> next).toList();   list.stream().flatMap(o -> o.fills().stream())
```
**Loop instead** when: index/previous element, running balance, multi-branch early exit, two-sum style hash lookup, checked exceptions.
**Pitfalls**: one terminal op per stream · no side effects in lambdas · `peek` may not run · `toMap` dup key → `IllegalStateException` · `groupingBy` = HashMap (unordered) · parallel only for big CPU-bound splittable work · `.reversed()` reverses the whole chain.

## Collections
| Need | Use | Key ops (cost) |
|---|---|---|
| count / sum per key | `HashMap` | `merge(k, 1L, Long::sum)` O(1) · `computeIfAbsent(k, x -> new ArrayList<>()).add(v)` · `getOrDefault` |
| sorted keys, price levels | `TreeMap` | `firstEntry/floorKey/ceilingKey/headMap/pollFirstEntry` O(log n); bids: `new TreeMap<>(reverseOrder())` |
| top-K, priority | `PriorityQueue` | min-heap default; `offer/poll` O(log n), `peek` O(1); iteration NOT sorted |
| stack / queue / window | `ArrayDeque` | `push/pop/peek`, `offer/poll`; no nulls |
| ordered / LRU | `LinkedHashMap` | `new LinkedHashMap<>(16, .75f, true)` + `removeEldestEntry` |
| list | `ArrayList` | get O(1), add end O(1)*, insert/remove middle O(n), contains O(n) |

Comparator: `comparing(A).thenComparing(B, reverseOrder()).thenComparingLong(C)` · `nullsLast(naturalOrder())` · never `a - b`.
Immutable: `List.of` (no nulls) · `List.copyOf` (snapshot) · `.toList()` · records + `List.copyOf` in compact ctor.
Java 21: `list.getFirst()/getLast()/reversed()`.

## Optional
`findX().map(..).filter(..).orElse(default)` · `orElseGet(() -> expensive())` · `orElseThrow(() -> new NotFound(..))` · `ofNullable` · never `get()` blindly, never as field/param.

## Money (BigDecimal)
`new BigDecimal("0.1")` never `new BigDecimal(0.1)` · compare with `compareTo`/`signum`, not `equals` (2.0 ≠ 2.00) · `divide(x, scale, RoundingMode.HALF_EVEN)` · `setScale(ccy.getDefaultFractionDigits(), mode)` · immutable: `total = total.add(x)` · round once at the end · `toPlainString()` · split with remainder distribution (33.34/33.33/33.33).

## Concurrency
- Check-then-act / read-modify-write = race. Fix: `synchronized` · `ReentrantLock` (`tryLock(t)`, unlock in `finally`) · CAS loop on `AtomicReference` · `chm.compute(k, ...)`/`merge`. Across instances: `UPDATE ... WHERE available >= :amt` / version column / DynamoDB condition.
- `volatile` = visibility, not atomicity. Counters: `AtomicLong` (need value) · `LongAdder` (hot metrics) · `ConcurrentHashMap<K, LongAdder>`.
- CF: `supplyAsync(s, executor)` · `thenApply` = map · `thenCompose` = flatMap · `thenCombine` = zip · `allOf` then `join` each · `exceptionally`/`handle` · `orTimeout`/`completeOnTimeout`. Collect futures to a list BEFORE joining.
- Virtual threads: `try (var ex = Executors.newVirtualThreadPerTaskExecutor()) { ... }` · one per task, never pooled · for blocking I/O, not CPU · `Semaphore` to throttle · Java 21: blocking in `synchronized` pins → `ReentrantLock`.
- Pools: `shutdown()` → `awaitTermination` → `shutdownNow()` · `Future.get(timeout)` · restore interrupt: `Thread.currentThread().interrupt()`.

## I/O and traps
```java
BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
int n = Integer.parseInt(in.readLine().trim());
StringTokenizer st = new StringTokenizer(in.readLine()); long q = Long.parseLong(st.nextToken());
PrintWriter out = new PrintWriter(System.out); ... out.flush();          // FLUSH
Scanner: after nextInt() call nextLine() once before reading a full line
```
`(long) a * b` · `lo + (hi - lo) / 2` · `Math.multiplyExact` · `Integer`/`String` with `.equals` · `Math.floorMod` · `'7' - '0'` · `split("\\.")`, `split("\\s+")` after `strip()` · `Arrays.toString` · `list.remove(Integer.valueOf(x))` · `StringBuilder` in loops.

## Say out loud
Restate → example by hand → approach + Big-O → model records → pure `solve()` → run sample → edge cases (empty, one, duplicates, ties, overflow) → trade-offs (why TreeMap, why long, why HALF_EVEN, why a loop here).
