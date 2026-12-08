# Streams in depth

> In a live round most "process this list of trades" tasks are 3-6 line stream pipelines. Being fluent here is
> the single biggest speed-up. Snippets: [StreamOperationsDemo](snippets/src/main/java/com/acme/invest/syntax/streams/StreamOperationsDemo.java),
> [CollectorsDemo](snippets/src/main/java/com/acme/invest/syntax/streams/CollectorsDemo.java),
> [StreamPitfallsDemo](snippets/src/main/java/com/acme/invest/syntax/streams/StreamPitfallsDemo.java),
> [LoopVsStream](snippets/src/main/java/com/acme/invest/syntax/streams/LoopVsStream.java).

## 1. Mental model

```mermaid
flowchart LR
    S["Source<br/>list.stream(), Arrays.stream,<br/>IntStream.range, Stream.of,<br/>Stream.iterate, map.entrySet().stream()"]
    I["Intermediate ops (lazy)<br/>filter, map, flatMap, mapMulti,<br/>distinct, sorted, peek,<br/>limit, skip, takeWhile, dropWhile"]
    T["Terminal op (runs everything)<br/>toList, collect, reduce, forEach,<br/>count, sum, min/max,<br/>anyMatch, findFirst"]
    S --> I --> T
```

- A stream is a **one-shot pipeline**, not a data structure. It holds no data and can be consumed once (`IllegalStateException: stream has already been operated upon or closed`).
- Intermediate operations are **lazy**: nothing happens until a terminal op. Elements flow **one at a time through the whole pipeline** (`peek T1, map T1, peek T2, map T2`), not stage by stage. That is why `filter(...).findFirst()` evaluates only until the first match.
- **Stateless** ops (`filter`, `map`) look at one element. **Stateful** ops (`sorted`, `distinct`) must see many or all elements before emitting; `sorted` on an infinite stream never ends.
- **Short-circuiting** ops (`limit`, `findFirst`, `anyMatch`, `takeWhile`) can stop early, which makes infinite streams usable.
- Lambdas must be **non-interfering** (don't modify the source) and ideally **stateless and side-effect free**. That is what makes the same pipeline correct sequentially and in parallel.

## 2. Operation reference

| Operation | Kind | Since | Use it for |
|---|---|---|---|
| `filter(pred)` | stateless | 8 | keep matching elements |
| `map(f)` / `mapToInt/Long/Double` / `mapToObj` | stateless | 8 | 1→1 transform; switch to/from primitive streams |
| `flatMap(t -> stream)` | stateless | 8 | 1→N: all fills of all orders |
| `mapMulti((t, sink) -> ...)` | stateless | 16 | 1→0..N without creating a Stream per element; often needs a type witness `.<String>mapMulti(...)` |
| `distinct()` | stateful | 8 | dedupe by `equals`/`hashCode`, keeps first occurrence and encounter order |
| `sorted()` / `sorted(cmp)` | stateful | 8 | full sort, stable for ordered streams |
| `limit(n)` / `skip(n)` | short-circuit / stateful | 8 | top-N, pagination (after a deterministic sort) |
| `takeWhile` / `dropWhile` | short-circuit | 9 | prefix of an **ordered** stream while a predicate holds (e.g. ask levels ≤ my limit); unlike `filter`, stops at the first failure |
| `peek(c)` | stateless | 8 | debugging only; may not run at all (see pitfalls) |
| `boxed()` | stateless | 8 | `IntStream` → `Stream<Integer>` to use collectors |
| `toList()` | terminal | 16 | unmodifiable list |
| `collect(collector)` | terminal | 8 | everything else (maps, grouping, joining) |
| `reduce(...)` | terminal | 8 | fold to one value: BigDecimal sum, max |
| `forEach` / `forEachOrdered` | terminal | 8 | side effects at the end (publish, log) |
| `count`, `sum`, `average`, `min`, `max`, `summaryStatistics` | terminal | 8 | numeric results |
| `anyMatch` / `allMatch` / `noneMatch` | short-circuit terminal | 8 | predicates over the stream; `allMatch` on empty = `true` |
| `findFirst` / `findAny` | short-circuit terminal | 8 | first element (`findAny` is faster in parallel, nondeterministic) |
| `Stream.iterate(seed, hasNext, next)` | source | 9 | a `for` loop as a stream |
| `Stream.ofNullable(x)` | source | 9 | 0 or 1 element |
| `Stream.concat(a, b)` | source | 8 | join two streams |
| `IntStream.range(a, b)` / `rangeClosed` | source | 8 | index loops, `[a, b)` and `[a, b]` |

Not on Java 21: `Stream.gather` (Gatherers, final in 24). Don't reach for it.

## 3. The recipes you must type from memory

```java
// filter + map + toList
List<String> filled = orders.stream().filter(o -> o.status() == FILLED).map(Order::orderId).toList();

// all fills of all orders
List<Fill> fills = orders.stream().flatMap(o -> o.fills().stream()).toList();

// BigDecimal sum (there is no BigDecimal sum(); reduce with identity ZERO)
BigDecimal notional = trades.stream().map(Trade::notional).reduce(BigDecimal.ZERO, BigDecimal::add);

// long sum without boxing
long qty = trades.stream().mapToLong(Trade::qty).sum();

// max by a field
Optional<Trade> biggest = trades.stream().max(Comparator.comparing(Trade::notional));

// top N
List<Trade> top3 = trades.stream().sorted(Comparator.comparing(Trade::notional).reversed()).limit(3).toList();

// index-aware
IntStream.range(0, list.size()).filter(i -> list.get(i).qty() > 100).findFirst();   // OptionalInt

// count per key, sorted output
Map<String, Long> perAccount = trades.stream().collect(groupingBy(Trade::accountId, TreeMap::new, counting()));

// net position per (account, isin)
Map<PositionKey, Long> net = trades.stream()
    .collect(groupingBy(t -> new PositionKey(t.accountId(), t.isin()), summingLong(Trade::signedQty)));

// BigDecimal sum per key
Map<String, BigDecimal> byCcy = trades.stream()
    .collect(groupingBy(Trade::currency, reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add)));

// last price per isin (duplicate keys!) in sorted order
Map<String, BigDecimal> lastPx = trades.stream()
    .collect(toMap(Trade::isin, Trade::price, (older, newer) -> newer, TreeMap::new));

// lookup by id
Map<String, Trade> byId = trades.stream().collect(toMap(Trade::tradeId, Function.identity()));

// VWAP in one pass
BigDecimal vwap = trades.stream().collect(teeing(
    reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add),
    summingLong(Trade::qty),
    (n, q) -> n.divide(BigDecimal.valueOf(q), 4, RoundingMode.HALF_EVEN)));

// top entry of a grouped map
Map.Entry<String, BigDecimal> topAccount = trades.stream()
    .collect(groupingBy(Trade::accountId, reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add)))
    .entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
```

## 4. Collectors reference

Use `import static java.util.stream.Collectors.*;` in an interview: it halves the typing.

| Collector | Result | Notes |
|---|---|---|
| `toList()`, `toSet()`, `toCollection(TreeSet::new)` | collection | `toCollection` when you need a specific type |
| `toUnmodifiableList/Set/Map` | immutable | reject nulls |
| `toMap(k, v)` | `HashMap` | **throws `IllegalStateException` on duplicate keys**, **NPE on null values** |
| `toMap(k, v, merge)` | `HashMap` | merge decides on duplicates: `Long::sum`, `(a, b) -> b` (keep last), `BigDecimal::max` |
| `toMap(k, v, merge, TreeMap::new)` | chosen map | `LinkedHashMap::new` to keep the order of a sorted stream |
| `groupingBy(k)` | `Map<K, List<T>>` (HashMap) | NPE on null keys |
| `groupingBy(k, downstream)` | `Map<K, D>` | downstream = any collector |
| `groupingBy(k, TreeMap::new, downstream)` | sorted map | deterministic output, ideal for printing and tests |
| `partitioningBy(pred[, downstream])` | `Map<Boolean, ...>` | always has both `true` and `false` keys |
| `counting()` | `Long` | boxed `Long`, not `int` |
| `summingInt/Long/Double` | number | |
| `averagingInt/Long/Double` | `Double` | never for money |
| `summarizingInt/Long/Double` | `XxxSummaryStatistics` | count, sum, min, max, average in one pass |
| `minBy(cmp)` / `maxBy(cmp)` | `Optional<T>` | unwrap with `collectingAndThen(maxBy(..), Optional::orElseThrow)` inside `groupingBy` (a group is never empty) |
| `mapping(f, downstream)` | | transform before collecting per group: ids per isin |
| `filtering(pred, downstream)` (9) | | unlike `filter` before `groupingBy`, keeps keys with zero matches |
| `flatMapping(f, downstream)` (9) | | flatten per group |
| `reducing(identity, mapper, op)` | | BigDecimal sum per group |
| `joining(sep[, prefix, suffix])` | `String` | on `Stream<String>` (map first) |
| `collectingAndThen(c, finisher)` | | post-process: `List::copyOf`, `Set::size`, unwrap Optional |
| `teeing(c1, c2, merger)` (12) | | two aggregations in one pass: VWAP, min+max, count+sum |

`groupingBy` returns a `HashMap`, whose iteration order is not specified. If you print it, compare it, or the
interviewer reads the output: pass `TreeMap::new`.

## 5. Primitive streams and boxing

- `IntStream`, `LongStream`, `DoubleStream` avoid an object per element and provide `sum()`, `average()`, `summaryStatistics()`, `max()` (returning `OptionalInt` etc.).
- `Stream<Long>.reduce(0L, Long::sum)` boxes every partial result. `mapToLong(Trade::qty).sum()` doesn't. On large data the difference is GC pressure and cache misses; in an interview it signals you know the cost.
- `mapToInt` on long data silently truncates when you cast; use `mapToLong` for quantities and cents.
- `Arrays.stream(int[])` → `IntStream`; `.boxed()` to sort with a comparator or use collectors.
- No `CharStream`: `"AAPL".chars()` gives an `IntStream` of code units; `mapToObj(c -> (char) c)` to get characters.

## 6. BigDecimal in streams

- Sum: `map(...).reduce(BigDecimal.ZERO, BigDecimal::add)`. Never `mapToDouble(BigDecimal::doubleValue).sum()`.
- Sum per group: `reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add)`.
- Average: sum then `divide(BigDecimal.valueOf(count), scale, RoundingMode.HALF_EVEN)`, or `teeing(sum, counting(), ...)`.
- Max/min: `reduce(BigDecimal::max)` or `max(Comparator.naturalOrder())`.
- Rounding happens **once**, at the end, at a defined scale. Rounding each element first changes the result.

## 7. Generating streams

```java
Stream.iterate(new BigDecimal("1000.00"),                                       // seed
               b -> b.compareTo(new BigDecimal("1200")) < 0,                   // hasNext (Java 9)
               b -> b.multiply(new BigDecimal("1.05")).setScale(2, HALF_EVEN))  // next
      .toList();                       // [1000.00, 1050.00, 1102.50, 1157.62]

Stream.iterate(1, i -> i + 1).limit(3).map("O-%03d"::formatted).toList();      // [O-001, O-002, O-003]
IntStream.rangeClosed(1, 5).sum();                                              // 15
Stream.generate(UUID::randomUUID).limit(3).toList();                            // must limit
```

## 8. Parallel streams: when NOT to use them

`parallelStream()` splits the source and runs chunks on the **shared** `ForkJoinPool.commonPool()` (sized to
about the number of cores minus one).

```mermaid
flowchart TD
    A[Want parallelStream?] --> B{Large data AND CPU-bound<br/>per-element work?}
    B -- no --> X[Stay sequential]
    B -- yes --> C{Source splits well?<br/>ArrayList, arrays, IntStream.range}
    C -- "no (LinkedList, iterate, I/O lines)" --> X
    C -- yes --> D{Lambdas stateless, no blocking I/O,<br/>reduction associative with true identity?}
    D -- no --> X
    D -- yes --> E{Running inside a server request path<br/>or sharing the common pool?}
    E -- yes --> F[Prefer a dedicated executor<br/>or keep sequential]
    E -- no --> G[Measure with JMH, then decide]
```

Do not use them when:

- **Data is small** (the usual case in business code): splitting and merging cost more than the work.
- **Work blocks on I/O** (HTTP, DB, Kafka): you starve the common pool that every other parallel stream and default `CompletableFuture` in the JVM shares. Use `CompletableFuture` with an executor or virtual threads.
- **Inside a web request** in a service under load: requests already run in parallel; adding parallelism per request just adds contention.
- **The source splits badly**: `LinkedList`, `Stream.iterate`, `BufferedReader.lines()`.
- **Order matters**: `forEach` on a parallel stream is unordered; `forEachOrdered`, `findFirst`, `limit` on ordered parallel streams add coordination cost.
- **Lambdas have side effects** (adding to an `ArrayList`) or the reduction is not associative or has a wrong identity: results become wrong, not just slow. [StreamPitfallsDemo](snippets/src/main/java/com/acme/invest/syntax/streams/StreamPitfallsDemo.java) shows `reduce(10, Integer::sum)` and subtraction giving different answers in parallel.

Rule to say: "I only go parallel for large, CPU-bound, splittable, stateless work, outside the request path, and only after measuring."

## 9. Pitfalls (all reproduced in StreamPitfallsDemo)

1. **No terminal operation** → nothing runs. A pipeline assigned to a variable and never consumed is dead code.
2. **Reusing a stream** → `IllegalStateException`. Keep the collection and call `.stream()` again.
3. **`peek` may be skipped**: since Java 9, `count()` can compute the size without running the pipeline when the size is known. `list.stream().peek(...).count()` prints nothing.
4. **Side effects into outside collections**: works sequentially by luck, breaks in parallel. Collect instead.
5. **`toMap` duplicate keys** → `IllegalStateException: Duplicate key X`; **null values** → NPE. Provide a merge function; filter nulls.
6. **Modifying the source** during the pipeline → undefined behaviour (often `ConcurrentModificationException`, in the demo an NPE because the check happens at the end). Use `removeIf` or collect a new list.
7. **Boxing** in hot paths: `Stream<Long>`/`reduce(0L, Long::sum)` vs `mapToLong().sum()`.
8. **Wrong reduce identity / non-associative op**: identity must satisfy `op(identity, x) == x`.
9. **Infinite stream + stateful op** (`iterate(...).sorted().limit(5)`) never finishes: put `limit` before `sorted`.
10. **Checked exceptions** don't fit `Function`: wrap in a method that converts to an unchecked domain exception. Don't swallow.
11. **`findFirst().get()`** on a possibly empty stream: decide the empty case (`orElse`, `orElseThrow` with a message).
12. **`.map(supplyAsync).map(join)` in one pipeline** is sequential: streams are lazy and process one element through all stages. Materialise the futures with `toList()` first.
13. **`sorted()` on non-`Comparable` elements** → `ClassCastException` at runtime. Pass a comparator.
14. **`Collectors.toList()` then `add`**: works today, not guaranteed. `toCollection(ArrayList::new)` if you need mutability.
15. **Readability**: a 15-line pipeline with nested lambdas is worse than a loop. Extract lambdas into named methods (`.map(this::toPosition)`).

## 10. Loop vs stream

```mermaid
flowchart TD
    A[Task over a collection] --> B{Transform / filter / group /<br/>aggregate each element independently?}
    B -- yes --> S[Stream]
    B -- no --> C{Need index, previous element,<br/>or a running state?}
    C -- yes --> L[Loop]
    C -- no --> D{Early exit with several<br/>branches or checked exceptions?}
    D -- yes --> L
    D -- no --> E{Would the stream need a<br/>mutable holder or nested streams O of n squared?}
    E -- yes --> L
    E -- no --> S
```

The 15 tasks in [LoopVsStream.java](snippets/src/main/java/com/acme/invest/syntax/streams/LoopVsStream.java), each implemented both ways and asserted equal:

| # | Task | Verdict | Why |
|---|---|---|---|
| 1 | ids of filled orders | Stream | filter-map-collect, no accumulator |
| 2 | BUY notional (BigDecimal) | Stream | `map` + `reduce(ZERO, add)` |
| 3 | count per status | Stream | `groupingBy` + `counting` |
| 4 | order ids by ISIN | Either | `computeIfAbsent` loop is equally clear |
| 5 | net position per (account, ISIN) | Stream | reads like the spec |
| 6 | largest order | Stream | `max(comparator)`; loop needs null handling |
| 7 | any rejected? | Stream | `anyMatch` short-circuits like `break` |
| 8 | top 2 by notional | Stream | `sorted` + `limit`, no defensive copy |
| 9 | first index above threshold | Loop | index-based |
| 10 | running cash balance | Loop | stateful scan; stream needs a side-effecting holder |
| 11 | consecutive price deltas | Either | index stream works; loop is more obvious |
| 12 | distinct ISINs in first-seen order | Stream | `distinct()` keeps encounter order |
| 13 | two-sum on quantities | Loop | one pass with a HashMap, O(n); a stream version is O(n²) or stateful |
| 14 | unrealised P&L per account | Either | stream fine if the lambda is extracted |
| 15 | first validation error | Loop | multi-branch early exit |

Performance note to have ready: for small collections a simple loop is usually a bit faster than a stream
(no pipeline objects, no lambdas), but the difference rarely matters in business code; readability and
correctness decide. In hot paths (matching engine inner loop, per-tick processing), prefer loops and primitive arrays.

## 11. Drills: write these by hand, timed (target: under 60 s each)

Given `List<Trade> trades` with `tradeId, accountId, isin, side, qty (long), price (BigDecimal), currency`:

1. Distinct accounts, sorted. → `trades.stream().map(Trade::accountId).distinct().sorted().toList()`
2. Total quantity bought. → `trades.stream().filter(t -> t.side() == BUY).mapToLong(Trade::qty).sum()`
3. Notional per currency (BigDecimal). → `groupingBy(Trade::currency, reducing(ZERO, Trade::notional, BigDecimal::add))`
4. Number of trades per ISIN, sorted by ISIN. → `groupingBy(Trade::isin, TreeMap::new, counting())`
5. Trade ids per account as `"T1,T2"` strings. → `groupingBy(Trade::accountId, mapping(Trade::tradeId, joining(",")))`
6. Largest trade per ISIN. → `toMap(Trade::isin, identity(), BinaryOperator.maxBy(comparing(Trade::notional)))`
7. Split buys and sells. → `partitioningBy(t -> t.side() == BUY)`
8. Accounts with net short positions. → group net qty per (account, isin), then `entrySet().stream().filter(e -> e.getValue() < 0).map(e -> e.getKey().accountId()).distinct()`
9. Second highest price. → `trades.stream().map(Trade::price).distinct().sorted(reverseOrder()).skip(1).findFirst()`
10. ISIN with the highest traded volume. → `groupingBy(isin, summingLong(qty))` then `entrySet().stream().max(comparingByValue()).map(Map.Entry::getKey)`
11. Min and max price in one pass. → `map(Trade::price).collect(teeing(minBy(Comparator.<BigDecimal>naturalOrder()), maxBy(Comparator.<BigDecimal>naturalOrder()), Range::new))` (the `<BigDecimal>` type witness is required: inference fails without it)
12. Is every trade in EUR? → `allMatch(t -> t.currency().equals("EUR"))` (true for an empty list!)
13. First 10 trade ids after sorting by id. → `sorted(comparing(Trade::tradeId)).limit(10).map(Trade::tradeId).toList()`
14. Average quantity. → `mapToLong(Trade::qty).average().orElse(0)`
15. Map tradeId → trade, failing loudly on duplicates. → `toMap(Trade::tradeId, identity())` (the default throw is what you want here)
