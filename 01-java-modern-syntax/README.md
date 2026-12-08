# 01 · Modern Java (21) syntax refresher for live coding

> Goal: write correct, idiomatic Java 21 **by hand**, under time pressure, in a HackerRank editor, and explain
> every line out loud. Streams first, loops when they are honestly better.

## What you must be able to say

1. "I model data as **records** with validation in the compact constructor, closed hierarchies as **sealed interfaces**, and I handle them with an **exhaustive pattern-matching switch**, so the compiler tells me when a new case appears."
2. "I default to **Streams** for transform/filter/group/aggregate work, and I know my **Collectors** (`groupingBy` with downstream, `toMap` with a merge function, `partitioningBy`, `teeing`). I switch to a **loop** for index or state carried across elements, multi-branch early exit, or when the stream needs a mutable holder."
3. "I pick collections by access pattern: `HashMap` with `merge`/`computeIfAbsent` for aggregation, `TreeMap` for ordered price levels, `PriorityQueue` for top-K and price-time priority, `ArrayDeque` for stacks, queues and sliding windows."
4. "Money is `BigDecimal` from a `String`, compared with `compareTo`, rounded with an explicit `RoundingMode` at a defined scale, never `double` and never `new BigDecimal(double)`."
5. "For concurrency I compose I/O with `CompletableFuture` on my own executor (virtual threads in 21), protect check-then-act with a lock, CAS, or `ConcurrentHashMap.compute`, and in a multi-instance service I push the invariant into the database with a conditional update."

---

## Map of this directory

| File | What it covers |
|---|---|
| [README.md](README.md) | Language features, red flags, interview Q&A, 60-second script (this file) |
| [CHEATSHEET.md](CHEATSHEET.md) | One page to read 10 minutes before the interview |
| [streams.md](streams.md) | Streams in depth: operations, every Collector, laziness, parallel, pitfalls, loop vs stream |
| [collections.md](collections.md) | Collections cheat sheet, Big-O table, HashMap/TreeMap/PriorityQueue/ArrayDeque idioms, Comparators |
| [concurrency.md](concurrency.md) | CompletableFuture, ExecutorService, virtual threads, atomics, locks, the reservation race |
| [money-bigdecimal.md](money-bigdecimal.md) | BigDecimal rules, rounding, allocation |
| [hackerrank-io.md](hackerrank-io.md) | Stdin/stdout templates, parsing traps, overflow, `==` traps, how to run the 60 minutes |

Snippets (all compiled and run with JDK 21; expected output is in a comment at the end of each file):

| Snippet | Topic |
|---|---|
| [lang/RecordsDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/RecordsDemo.java) | `Money` and `Order` records, compact constructors, cross-field validation, withers, defensive copies |
| [lang/SealedAndPatternsDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/SealedAndPatternsDemo.java) | Sealed `OrderEvent`, record patterns, nested patterns, `when` guards, `case null`, enhanced `instanceof` |
| [lang/ModernSyntaxDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/ModernSyntaxDemo.java) | Switch expressions + `yield`, order state machine, text blocks, `var`, String helpers, Sequenced Collections |
| [lang/OptionalDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/OptionalDemo.java) | Optional done right: `map`/`flatMap`/`orElseGet`/`orElseThrow`/`or`/`stream` |
| [lang/ImmutabilityDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/ImmutabilityDemo.java) | `List.of`, `copyOf`, `toList()` vs `Collectors.toList()`, views vs copies |
| [collections/CollectionsDemo.java](snippets/src/main/java/com/acme/invest/syntax/collections/CollectionsDemo.java) | HashMap idioms, TreeMap price levels, top-K heap, deque sliding window, Comparator chaining, LRU |
| [collections/MiniMatchingEngine.java](snippets/src/main/java/com/acme/invest/syntax/collections/MiniMatchingEngine.java) | Price-time priority order book (`TreeMap<BigDecimal, ArrayDeque<Order>>`) |
| [streams/StreamOperationsDemo.java](snippets/src/main/java/com/acme/invest/syntax/streams/StreamOperationsDemo.java) | Every intermediate/terminal op, `mapMulti`, `takeWhile`, 3 forms of `reduce`, ranges, `iterate` |
| [streams/CollectorsDemo.java](snippets/src/main/java/com/acme/invest/syntax/streams/CollectorsDemo.java) | 23 collector recipes: groupingBy + downstream, toMap, partitioningBy, teeing, VWAP, average cost |
| [streams/StreamPitfallsDemo.java](snippets/src/main/java/com/acme/invest/syntax/streams/StreamPitfallsDemo.java) | Laziness, reuse, `peek` skipped, side effects, duplicate keys, wrong identity in parallel |
| [streams/LoopVsStream.java](snippets/src/main/java/com/acme/invest/syntax/streams/LoopVsStream.java) | 15 tasks written both ways with a verdict per task |
| [concurrency/CompletableFutureDemo.java](snippets/src/main/java/com/acme/invest/syntax/concurrency/CompletableFutureDemo.java) | Portfolio valuation: fan-out/fan-in, `thenCompose`/`thenCombine`/`allOf`, errors, timeouts |
| [concurrency/ExecutorsAndVirtualThreadsDemo.java](snippets/src/main/java/com/acme/invest/syntax/concurrency/ExecutorsAndVirtualThreadsDemo.java) | Fixed pools, `invokeAll`, shutdown idiom, 10,000 virtual threads, Semaphore throttling |
| [concurrency/BalanceReservationDemo.java](snippets/src/main/java/com/acme/invest/syntax/concurrency/BalanceReservationDemo.java) | The overdraft race reproduced deterministically, then fixed 4 ways |
| [concurrency/AtomicsAndCountersDemo.java](snippets/src/main/java/com/acme/invest/syntax/concurrency/AtomicsAndCountersDemo.java) | `count++` vs `volatile` vs `synchronized` vs `AtomicLong` vs `LongAdder` vs CHM `merge` |
| [money/BigDecimalDemo.java](snippets/src/main/java/com/acme/invest/syntax/money/BigDecimalDemo.java) | 13 BigDecimal pitfalls with output |
| [io/FastIoTemplate.java](snippets/src/main/java/com/acme/invest/syntax/io/FastIoTemplate.java) | BufferedReader + StringTokenizer + PrintWriter template (with [input](snippets/src/main/java/com/acme/invest/syntax/io/FastIoTemplate.input.txt)) |
| [io/ScannerTemplate.java](snippets/src/main/java/com/acme/invest/syntax/io/ScannerTemplate.java) | Scanner, the `nextInt()`/`nextLine()` trap, read until EOF (with [input](snippets/src/main/java/com/acme/invest/syntax/io/ScannerTemplate.input.txt)) |
| [io/InterviewTrapsDemo.java](snippets/src/main/java/com/acme/invest/syntax/io/InterviewTrapsDemo.java) | Overflow, Integer cache, `==` on String, division/modulo, split, arrays, ternary unboxing |

Run any snippet alone with the single-file launcher, or everything with the checker:

```bash
cd snippets
java src/main/java/com/acme/invest/syntax/lang/RecordsDemo.java
java src/main/java/com/acme/invest/syntax/io/FastIoTemplate.java < src/main/java/com/acme/invest/syntax/io/FastIoTemplate.input.txt
./verify.sh   # javac --release 21 -Xlint:all on all files, then runs each and diffs against its expected output
```

---

## 0. What changed since Java 8 (so you know what is safe to use on 21)

| Version | Feature you will actually type | Status on 21 |
|---|---|---|
| 9 | `List.of`/`Set.of`/`Map.of`, `Optional.or/ifPresentOrElse/stream`, `takeWhile/dropWhile`, `Stream.iterate(seed, hasNext, next)` | final |
| 10 | `var`, `List.copyOf`, `Collectors.toUnmodifiableList` | final |
| 11 | `String.isBlank/strip/lines/repeat`, `Optional.isEmpty` | final |
| 12 | `Collectors.teeing` | final |
| 14 | switch expressions (`->`, `yield`) | final |
| 15 | text blocks | final |
| 16 | records, `instanceof` pattern, `Stream.toList()`, `mapMulti` | final |
| 17 | sealed classes/interfaces | final |
| 18 | UTF-8 as default charset (JEP 400), `@snippet` in Javadoc, simple web server (`jwebserver`) | final |
| 19 | `ExecutorService` is `AutoCloseable` (try-with-resources) | final |
| 21 | pattern matching for switch (JEP 441), record patterns (JEP 440), virtual threads (JEP 444), Sequenced Collections (JEP 431) | final |
| 21 | unnamed patterns `_`, string templates, unnamed classes, structured concurrency, scoped values | **preview: do not use** in an interview (needs `--enable-preview`) |
| 22+ | `_` unnamed variables final in 22; Stream Gatherers final in 24; `synchronized` no longer pins virtual threads in 24 (JEP 491) | not on 21 |

Why it matters: if the HackerRank language dropdown is set to an older Java, records and pattern switches will
not compile. HackerRank's execution-environment page lists Java 21 (OpenJDK 21.0.x) next to 7, 8, 15 and 17;
pick it explicitly. See [hackerrank-io.md](hackerrank-io.md).

---

## 1. Records

A record is a **transparent, shallowly immutable carrier**: the compiler generates the private final fields, the
canonical constructor, accessors (`order.qty()`, not `getQty()`), `equals`, `hashCode` and `toString`.

```java
record Money(BigDecimal amount, Currency currency) {
    Money {                                          // compact constructor: validate / normalise parameters
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        amount = amount.setScale(currency.getDefaultFractionDigits(), RoundingMode.HALF_EVEN);
    }                                                // fields are assigned implicitly AFTER this block
    Money plus(Money o) { /* check currency */ return new Money(amount.add(o.amount), currency); }
}
```

Key points (from [RecordsDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/RecordsDemo.java)):

- **Compact constructor** is the single place for invariants. You may reassign parameters (normalise scale, default a status), you may not assign `this.x`.
- **Cross-field validation** belongs there too: a `LIMIT` order needs a positive `limitPrice`, a `MARKET` order must not have one.
- **Defensive copy** of collections: `orders = List.copyOf(orders);` otherwise the caller can mutate the record's list.
- **Normalise BigDecimal scale** in the constructor, because record `equals` uses `BigDecimal.equals`, which is scale-sensitive (`10.0` ≠ `10.00`).
- No setters: state transitions return a copy (`order.withStatus(FILLED)`), which is exactly what you want for events and value objects.
- Allowed: static fields/methods, instance methods, implementing interfaces, nested/local records. Not allowed: extending a class, extra instance fields.

**Trade-offs to say out loud**

| Use a record for | Don't use a record for |
|---|---|
| DTOs, API requests/responses, Kafka event payloads, value objects (`Money`, `PositionKey`), composite map keys, intermediate stream results | JPA entities (need a no-arg constructor, mutable state, proxies), objects with identity and lifecycle, classes needing inheritance |

Jackson (2.12+) and Spring Boot 3 bind records natively. A record as a composite `HashMap` key is better than string concatenation (`acc + "|" + isin`): no separator bugs, correct `equals`/`hashCode` for free.

---

## 2. Sealed interfaces + pattern matching for switch + record patterns

```mermaid
classDiagram
    class OrderEvent {
        <<sealed interface>>
        orderId()
    }
    OrderEvent <|.. OrderPlaced
    OrderEvent <|.. OrderFilled
    OrderEvent <|.. OrderCancelled
    OrderEvent <|.. OrderRejected
    class RejectReason {
        <<sealed interface>>
    }
    OrderRejected --> RejectReason
    RejectReason <|.. InsufficientFunds
    RejectReason <|.. MarketClosed
    RejectReason <|.. RiskLimit
```

```java
sealed interface OrderEvent permits OrderPlaced, OrderFilled, OrderCancelled, OrderRejected { String orderId(); }

static String nextStatus(OrderEvent e) {
    return switch (e) {                                  // exhaustive: no default
        case OrderPlaced p                              -> "VALIDATED";
        case OrderFilled f when f.remainingQty() > 0    -> "PARTIALLY_FILLED";  // guard; must precede the general case
        case OrderFilled f                              -> "FILLED";
        case OrderCancelled c                           -> "CANCELLED";
        case OrderRejected(var id, InsufficientFunds(var req, var avail)) -> "REJECTED";  // nested record pattern
        case OrderRejected r                            -> "REJECTED";
    };
}
```

Why it matters:

- **Exhaustiveness**: the compiler knows every permitted subtype. Add `OrderExpired` and every switch without a `default` stops compiling. A `default` branch throws that safety away, so leave it out on sealed types.
- **Replaces the Visitor pattern** for most use cases: data (records) and behaviour (switch) are separate, which suits event handlers (`orders.v1` consumers) and anything you would otherwise write as an `instanceof` chain.
- **Record patterns** deconstruct in place: `case OrderFilled(var id, var filled, var rem, var px) when rem == 0`.
- **Dominance**: a more specific case (with a guard, or a subtype) must come before a more general one, or it is a compile error.
- **`case null`**: a pattern switch throws NPE on a null selector unless you add `case null` (Java 21).
- **Sealed vs enum**: enum when the variants carry no different data (`Side`, `OrderStatus`); sealed + records when each variant has its own fields.

Enhanced `instanceof` (Java 16) is the one-off version: `if (payload instanceof OrderPlaced p && p.side() == BUY) { ... p.limitPrice() ... }`. The binding `p` is in scope only where the test is definitely true.

Full example: [SealedAndPatternsDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/SealedAndPatternsDemo.java).

---

## 3. Switch expressions

```java
static boolean isValidTransition(OrderStatus from, OrderStatus to) {
    return switch (from) {
        case NEW -> to == VALIDATED || to == REJECTED;
        case VALIDATED -> to == ROUTED || to == CANCELLED || to == REJECTED;
        case ROUTED, PARTIALLY_FILLED -> to == PARTIALLY_FILLED || to == FILLED || to == CANCELLED;
        case FILLED, CANCELLED, REJECTED -> false;      // terminal
    };
}
```

```mermaid
stateDiagram-v2
    [*] --> NEW
    NEW --> VALIDATED
    NEW --> REJECTED
    VALIDATED --> ROUTED
    VALIDATED --> CANCELLED
    VALIDATED --> REJECTED
    ROUTED --> PARTIALLY_FILLED
    ROUTED --> FILLED
    ROUTED --> CANCELLED
    PARTIALLY_FILLED --> PARTIALLY_FILLED
    PARTIALLY_FILLED --> FILLED
    PARTIALLY_FILLED --> CANCELLED
    FILLED --> [*]
    CANCELLED --> [*]
    REJECTED --> [*]
```

- Arrow form: no fall-through, no `break`, several labels per case, and the switch **is an expression** (it yields a value).
- Exhaustive over an enum: no `default` needed, and you get a compile error when a constant is added (only for switch *expressions* and pattern switches; an old-style switch *statement* on an enum is not checked).
- Block body: `case SELL -> { validate(); yield -qty; }` — `yield`, not `return`.

---

## 4. Text blocks

```java
String json = """
        {
          "type": "OrderPlaced",
          "orderId": "%s"
        }""".formatted(orderId);      // closing """ on the last line = no trailing newline
```

- Incidental indentation is removed relative to the least-indented line, including the closing `"""`.
- `\` at end of line joins lines (handy for long SQL); `\s` keeps a trailing space.
- Use for JSON test fixtures, SQL, expected outputs in tests. Never build real JSON for production with `formatted` (escaping): use Jackson.

## 5. `var`

- Use when the type is obvious from the right-hand side: `var byIsin = new HashMap<String, List<Order>>();`, `for (var e : map.entrySet())`.
- Avoid when it hides the type: `var x = service.load();`. Watch `var list = new ArrayList<>();` → `ArrayList<Object>`, and `var qty = 10;` → `int` (use `10L` if you need a `long`).
- Only for local variables (and lambda params since 11). Not fields, parameters, or return types; not `var x = null;` or a bare lambda.

## 6. Optional done right

Optional is a **return type** that says "may be absent". Rules ([OptionalDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/OptionalDemo.java)):

- Chain: `findPosition(acc, isin).filter(p -> p.qty() > 0).flatMap(p -> findQuote(p.isin()).map(...)).orElse(ZERO)`.
- `orElse(x)` always evaluates `x`; `orElseGet(supplier)` only when empty. Use `orElseGet` for anything non-trivial.
- `orElseThrow(() -> new NotFoundException(...))` with a domain exception; bare `get()` is a smell.
- `Optional.of(null)` throws; use `ofNullable` for maybe-null values.
- Don't use it for fields, parameters, collection elements, or return `null` from a method declared `Optional`.
- `optional.stream()` + `flatMap(Optional::stream)` drops empties in a pipeline. For primitives use `OptionalInt/Long/Double`.

## 7. Immutability

([ImmutabilityDemo.java](snippets/src/main/java/com/acme/invest/syntax/lang/ImmutabilityDemo.java))

| Creates | Mutable? | Nulls? | Notes |
|---|---|---|---|
| `List.of(...)`, `Set.of`, `Map.of` | no | **rejected** (even `contains(null)` throws) | `Set.of`/`Map.of` reject duplicates; iteration order of Set/Map unspecified; `Map.of` up to 10 pairs, then `Map.ofEntries` |
| `List.copyOf(c)` | no | rejected | snapshot; no copy if `c` is already immutable |
| `Collections.unmodifiableList(l)` | no (view) | allowed | **sees later changes** to `l` |
| `stream.toList()` (16) | no | allowed | default choice |
| `Collectors.toList()` | in practice yes (ArrayList) | allowed | mutability not guaranteed by the spec: use `toCollection(ArrayList::new)` if you mutate |
| `Collectors.toUnmodifiableList()` | no | rejected | |

Immutability is **shallow**: an immutable list of mutable objects can still change. Records of records of `BigDecimal`/`String` are deeply immutable, which is why they work so well for events.

## 8. Sequenced Collections (Java 21)

`list.getFirst()`, `list.getLast()`, `list.reversed()`, `linkedHashSet.addFirst(x)`, `linkedHashMap.firstEntry()/lastEntry()/pollFirstEntry()`.
One API for "first/last" across `List`, `Deque`, `LinkedHashSet`, `LinkedHashMap`, `TreeSet`, `TreeMap`. Replaces `list.get(list.size() - 1)`. `getFirst()` on an empty list throws `NoSuchElementException`.

---

## 9. Where the rest lives

- **Streams** (the biggest part of a live round): [streams.md](streams.md)
- **Collections and Big-O**: [collections.md](collections.md)
- **Concurrency**: [concurrency.md](concurrency.md)
- **Money**: [money-bigdecimal.md](money-bigdecimal.md)
- **HackerRank I/O and traps**: [hackerrank-io.md](hackerrank-io.md)

---

## Common mistakes / red flags

Things that make an interviewer write "rusty" in the feedback:

1. `double` for prices or cash, `new BigDecimal(0.1)`, `bigDecimal.equals(other)` for value comparison, `divide` without scale and rounding.
2. `==` on `Integer`, `Long` or `String`. Passes small tests (Integer cache −128..127), fails in production.
3. `int` for quantity × price or for sums of large values; `(lo + hi) / 2`.
4. `Collectors.toMap` without a merge function on a key that can repeat → `IllegalStateException: Duplicate key`.
5. Mutating an outside list from `forEach`/`map` instead of collecting; logic inside `peek`.
6. `stream().forEach(...)` used as a loop with side effects where a plain `for` is clearer, or the reverse: 15 lines of nested loops for a `groupingBy`.
7. `optional.get()` without a check; `Optional` as a field or parameter; returning `null` from an `Optional` method.
8. `default` branch on a switch over a sealed type or enum (kills exhaustiveness checking).
9. Records with a mutable `List` component and no `List.copyOf`.
10. `Comparator.comparing(a).thenComparing(b).reversed()` when only `b` should be reversed.
11. Iterating a `PriorityQueue` expecting sorted order (only `poll()` is ordered).
12. Check-then-act on shared state (`if (balance >= x) balance -= x`) without a lock/CAS/atomic `compute`; `map.get` + `map.put` on a `ConcurrentHashMap`.
13. Blocking I/O in `CompletableFuture.supplyAsync` without an executor (runs on the shared common pool); `.map(supplyAsync).map(join)` in one lazy pipeline (sequential).
14. `parallelStream()` "for speed" in a request handler, on small data, or with blocking calls.
15. `PrintWriter` not flushed on HackerRank → empty output; `Scanner.nextInt()` followed by `nextLine()` reading an empty string.

---

## Interview questions

1. **What does a compact constructor do, and when do the fields get assigned?**
   It is the canonical constructor without the parameter list. It runs your validation/normalisation on the parameters; the fields are assigned from the (possibly reassigned) parameters implicitly at the end. You cannot assign `this.field` inside it.

2. **Why can't a JPA entity be a record?**
   JPA needs a no-arg constructor, mutable fields set by the provider, and often proxy subclasses for lazy loading. Records are final, immutable, and have only the canonical constructor. Records are perfect for DTOs and projections next to the entity.

3. **Why normalise `BigDecimal` scale in a record's constructor?**
   Record `equals` delegates to each component's `equals`; `BigDecimal.equals` compares scale, so `Money(10.0, EUR)` ≠ `Money(10.00, EUR)`. Normalising to the currency's minor units makes equality and hashing match business meaning.

4. **What does `sealed` buy you over a normal interface?**
   A closed, known set of subtypes. The compiler can check switch exhaustiveness, so adding a variant breaks every non-exhaustive handler at compile time instead of failing at runtime in a `default` branch. It also documents the domain: an order event is exactly one of these four.

5. **When would you pick an enum over a sealed hierarchy?**
   When the variants are just labels or carry the same fields (`Side`, `OrderStatus`). Sealed + records when variants carry different data (`InsufficientFunds(required, available)` vs `MarketClosed(venue)`).

6. **What is a guarded pattern and what is dominance?**
   `case OrderFilled f when f.remainingQty() == 0`. Cases are tried top to bottom; a case that would match everything a later case matches "dominates" it, which is a compile error. So specific/guarded cases go first.

7. **How does a pattern switch treat `null`?**
   It throws `NullPointerException` unless there is an explicit `case null` (which can be combined: `case null, default ->`).

8. **`orElse` vs `orElseGet`?**
   `orElse(x)` evaluates `x` eagerly even when the Optional has a value; `orElseGet` takes a `Supplier` and evaluates lazily. Matters when the default is a remote call or an allocation.

9. **`Stream.toList()` vs `Collectors.toList()` vs `toUnmodifiableList()`?**
   `toList()` is unmodifiable and allows nulls; `Collectors.toList()` makes no guarantee on mutability (today an `ArrayList`); `toUnmodifiableList()` is unmodifiable and rejects nulls. Default to `toList()`; use `toCollection(ArrayList::new)` when you really need to mutate.

10. **`List.copyOf` vs `Collections.unmodifiableList`?**
    `copyOf` is a snapshot (later changes to the source are not visible) and rejects nulls; `unmodifiableList` is a read-only view that reflects later changes to the backing list.

11. **When is `var` a bad idea?**
    When the right-hand side doesn't reveal the type (method calls returning domain types), with the diamond (`new ArrayList<>()` gives `ArrayList<Object>`), and with numeric literals where `int` vs `long` matters.

12. **What does a switch expression give you over the old statement?**
    It returns a value, has no fall-through, allows multiple labels per case, and is checked for exhaustiveness on enums and sealed types.

13. **Why did Java add Sequenced Collections?**
    There was no common API for "first/last/reversed" across ordered collections (`list.get(0)`, `deque.peekFirst()`, `sortedSet.first()`, iterating a `LinkedHashSet`). Java 21 adds `SequencedCollection`/`SequencedMap` with `getFirst/getLast/reversed/addFirst/...`.

14. **Is `List.of(new StringBuilder())` immutable?**
    The list is; its element isn't. Immutability is shallow. Deep immutability comes from immutable components all the way down (records of `String`, `BigDecimal`, other records, immutable lists).

15. **Which Java 21 features would you avoid in a live round and why?**
    Preview features (unnamed patterns `_`, string templates, unnamed classes, structured concurrency, scoped values): they need `--enable-preview`, which the grader won't pass, and string templates were later removed altogether.

16. **How do you represent a composite key, e.g. position per account and ISIN?**
    A record `PositionKey(accountId, isin)`; it has value-based `equals`/`hashCode`, can't suffer separator collisions like `"A|B"` strings, and can be used in `groupingBy`.

17. **How would you model the order lifecycle in code?**
    An `OrderStatus` enum plus a pure `isValidTransition(from, to)` switch expression, and status changes produced by events (`OrderFilled` → `PARTIALLY_FILLED`/`FILLED`) via an exhaustive pattern switch. The order itself is an immutable record updated by `withStatus`, persisted with optimistic locking.

---

## Explain it in 60 seconds

> "In modern Java I model the domain with **records**: `Order`, `Money`, `Fill` are immutable carriers, and the
> compact constructor is where I enforce invariants: positive quantity, a limit price only on limit orders,
> money scale normalised to the currency's minor units so `equals` behaves. Events like `OrderPlaced`,
> `OrderFilled`, `OrderRejected` form a **sealed interface**, and I handle them with a **pattern-matching switch**
> with record deconstruction and guards, no `default`, so adding a new event breaks compilation where it is not
> handled. For data processing I reach for **streams** first: `groupingBy` with a downstream collector for
> positions per account, `toMap` with a merge function, `teeing` for a VWAP in one pass, `reduce(ZERO, add)` for
> money. I drop to a plain loop when I need an index, a running state like a cash balance, or a multi-branch
> early exit. Money is always `BigDecimal` from strings with explicit rounding. For concurrency, I compose remote
> calls with `CompletableFuture` on a virtual-thread executor and protect check-then-act with a lock, CAS or
> `ConcurrentHashMap.compute`, and in production I put that invariant in the database too."
