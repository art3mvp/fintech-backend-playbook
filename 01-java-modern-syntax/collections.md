# Collections cheat sheet

> Snippets: [CollectionsDemo.java](snippets/src/main/java/com/acme/invest/syntax/collections/CollectionsDemo.java),
> [MiniMatchingEngine.java](snippets/src/main/java/com/acme/invest/syntax/collections/MiniMatchingEngine.java).

## 1. Choosing a collection

```mermaid
flowchart TD
    A[What do you need?] --> B{Key -> value?}
    B -- yes --> C{Ordered by key?<br/>floor/ceiling/range}
    C -- yes --> TM[TreeMap]
    C -- no --> D{Insertion or access order?<br/>LRU}
    D -- yes --> LHM[LinkedHashMap]
    D -- no --> E{Enum keys?}
    E -- yes --> EM[EnumMap]
    E -- no --> F{Shared across threads?}
    F -- yes --> CHM[ConcurrentHashMap]
    F -- no --> HM[HashMap]
    B -- no --> G{Unique elements?}
    G -- yes --> H{Sorted?}
    H -- yes --> TS[TreeSet]
    H -- no --> HS[HashSet / LinkedHashSet]
    G -- no --> I{Always need the min/max next?}
    I -- yes --> PQ[PriorityQueue]
    I -- no --> J{Add/remove at the ends?<br/>stack, queue, window}
    J -- yes --> AD[ArrayDeque]
    J -- no --> AL[ArrayList]
```

## 2. Big-O table

n = size. "Amortised" = occasionally a resize costs O(n), averaged out.

| Structure | get / contains | add / put | remove | iterate in order | notes |
|---|---|---|---|---|---|
| `ArrayList` | `get(i)` O(1); `contains` O(n) | append O(1) amortised; insert at i O(n) | by index O(n) (shift); last O(1) | O(n), index order | default list; cache friendly |
| `LinkedList` | `get(i)` O(n) | ends O(1) | ends O(1), via iterator O(1) | O(n) | almost never the right answer; use `ArrayDeque` |
| `ArrayDeque` | ends O(1); `contains` O(n) | ends O(1) amortised | ends O(1) | O(n) | stack + queue; no nulls |
| `HashMap` / `HashSet` | O(1) average | O(1) average | O(1) average | O(capacity + n), **no order** | worst case O(log n) per bucket since Java 8 when keys are `Comparable` (treeified bins), O(n) otherwise |
| `LinkedHashMap` / `LinkedHashSet` | O(1) | O(1) | O(1) | insertion (or access) order | LRU with `accessOrder=true` |
| `TreeMap` / `TreeSet` | O(log n) | O(log n) | O(log n) | sorted, O(n) | `first/last/floor/ceiling/higher/lower` O(log n); `headMap/tailMap/subMap` views |
| `PriorityQueue` | `peek` O(1); `contains` O(n) | `offer` O(log n) | `poll` O(log n); `remove(Object)` O(n) | iteration **not** sorted | building from a collection is O(n) |
| `EnumMap` / `EnumSet` | O(1) | O(1) | O(1) | enum ordinal order | array/bit-vector backed |
| `ConcurrentHashMap` | O(1) average, lock-free reads | O(1) average | O(1) average | weakly consistent | no null keys/values |
| Sorting `List.sort` / `Arrays.sort(Object[])` | | | | O(n log n) | TimSort, **stable** |
| `Arrays.sort(int[])` | | | | O(n log n) average | dual-pivot quicksort; stability irrelevant for primitives |
| `Collections.binarySearch` / `Arrays.binarySearch` | O(log n) | | | | list/array must be sorted by the same order |

## 3. HashMap idioms (the 5 you'll use in every round)

```java
counts.merge(key, 1L, Long::sum);                                   // counter / accumulator
notional.merge(acc, t.notional(), BigDecimal::add);                 // BigDecimal accumulator
byAcc.computeIfAbsent(acc, k -> new ArrayList<>()).add(tradeId);    // multimap
long q = pos.getOrDefault(isin, 0L);                                // read with default, no insert
pos.merge(isin, delta, (o, d) -> o + d == 0 ? null : o + d);       // returning null REMOVES the entry
```

- `merge(k, v, f)`: if absent put `v`, else put `f(old, v)`; if `f` returns `null`, the key is removed (position closed).
- `compute(k, (k, old) -> ...)`: full control, `old` may be null. `computeIfPresent` runs only if present.
- `putIfAbsent(k, v)`: returns the existing value or null. Prefer `computeIfAbsent` when creating `v` is expensive.
- Iterate `entrySet()`, not `keySet()` + `get()` (two lookups).
- Never modify a `HashMap` while iterating it with a for-each (`ConcurrentModificationException`); use `entrySet().removeIf(...)` or an explicit `Iterator.remove()`.
- `HashMap` allows one null key and null values; `getOrDefault` returns null (not the default) if the key is mapped to null.
- **Key contract**: keys must have consistent `equals`/`hashCode` and must not change while in the map. Records give this for free. `BigDecimal` keys: `2.0` and `2.00` are different `HashMap` keys but the same `TreeMap` key.

## 4. TreeMap for price levels

```java
NavigableMap<BigDecimal, Long> bids = new TreeMap<>(Comparator.reverseOrder()); // best = highest
NavigableMap<BigDecimal, Long> asks = new TreeMap<>();                          // best = lowest

bids.merge(price, qty, Long::sum);           // aggregate depth per level
bids.firstEntry();                           // best bid, O(log n)
asks.firstKey().subtract(bids.firstKey());   // spread
asks.floorKey(p);  asks.ceilingKey(p);       // nearest level <= p / >= p
asks.headMap(limit, true).values()           // all levels up to my limit (inclusive): liquidity
asks.pollFirstEntry();                       // remove best level once consumed
```

Why `TreeMap` and not `HashMap` + sort: the book changes on every order, and you need the best level after each
change. `TreeMap` keeps it sorted with O(log L) updates; sorting a HashMap each time is O(L log L).

[MiniMatchingEngine](snippets/src/main/java/com/acme/invest/syntax/collections/MiniMatchingEngine.java) is the classic
live-coding exercise: `TreeMap<BigDecimal, ArrayDeque<Order>>` per side gives **price priority** (map order) and
**time priority** (FIFO deque per level). Trades execute at the resting order's price. Cancel by id would add a
`HashMap<String, Order>` index.

## 5. PriorityQueue (binary heap)

```java
// Top-K largest by notional: MIN-heap of size K -> O(n log k)
PriorityQueue<Trade> heap = new PriorityQueue<>(Comparator.comparing(Trade::notional));
for (Trade t : trades) { heap.offer(t); if (heap.size() > k) heap.poll(); }

// Price-time priority for bids: highest price first, then earliest timestamp
PriorityQueue<Bid> q = new PriorityQueue<>(Comparator.comparing(Bid::price).reversed().thenComparingLong(Bid::ts));
```

- Default is a **min**-heap by natural order. Max-heap: `new PriorityQueue<>(Comparator.reverseOrder())`.
- Only `peek`/`poll` respect priority; `toString`, for-each and `stream()` show heap array order.
- Updating an element's priority in place breaks the heap: remove (O(n)), change, re-insert; or insert a new version and skip stale ones when polled ("lazy deletion").
- Top-K: min-heap of size K for the K largest (evict the smallest), max-heap for the K smallest. Say the complexity: O(n log k) time, O(k) space.

## 6. ArrayDeque: stack, queue, sliding window

```java
Deque<String> stack = new ArrayDeque<>(); stack.push(x); stack.pop(); stack.peek();       // LIFO
Deque<String> queue = new ArrayDeque<>(); queue.offer(x); queue.poll(); queue.peek();     // FIFO
```

- Prefer it over `Stack` (synchronized, extends `Vector`) and `LinkedList` (node per element).
- No nulls (it uses null to mean "empty"). `poll`/`peek` return null when empty; `pop`/`remove`/`element` throw.
- **Monotonic deque** for rolling max/min over a window in O(n): keep indices with decreasing values; drop from the head when out of the window, drop from the tail while dominated by the new value. In [CollectionsDemo](snippets/src/main/java/com/acme/invest/syntax/collections/CollectionsDemo.java): rolling 3-tick max price.

## 7. Comparator chaining

```java
Comparator.comparing(Trade::accountId)                          // natural order of the key
    .thenComparing(Trade::notional, Comparator.reverseOrder())  // reverse ONLY this key
    .thenComparingLong(Trade::ts);                              // primitive variant, no boxing
```

- `.reversed()` at the end reverses **everything before it**, a frequent bug.
- With lambdas, inference can fail: `comparing(t -> t.accountId()).reversed()` doesn't compile (`t` becomes `Object`). Use method references or `comparing((Trade t) -> t.accountId())`.
- Nulls: `Comparator.nullsFirst(...)`/`nullsLast(...)`, otherwise NPE.
- Never `(a, b) -> a.qty - b.qty`: overflow flips the sign. Use `Integer.compare`/`Long.compare`/`comparingLong`.
- `Map.Entry.comparingByValue()` / `comparingByKey()` for sorting map entries; for value DESC then key ASC: `Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())` (note the explicit type witness).
- Comparator must be consistent with `equals` when used by `TreeMap`/`TreeSet`, otherwise "different" elements that compare as 0 are merged (one is lost).

## 8. LinkedHashMap LRU, EnumMap, Collections utilities

```java
Map<String, BigDecimal> lru = new LinkedHashMap<>(16, 0.75f, true) {          // accessOrder = true
    @Override protected boolean removeEldestEntry(Map.Entry<String, BigDecimal> e) { return size() > MAX; }
};
Map<Side, Long> bySide = new EnumMap<>(Side.class);
```

Handy one-liners: `Collections.frequency(list, x)`, `Collections.max(coll, cmp)`, `Collections.nCopies(n, x)`,
`Collections.reverse(list)`, `Collections.swap(list, i, j)`, `Arrays.fill(arr, -1)`, `Arrays.copyOfRange(arr, a, b)`,
`List.subList(a, b)` (a view: changes write through).

## 9. Interview questions

1. **How does `HashMap` work?** Array of buckets indexed by a spread of `hashCode()`; collisions chain in a list, converted to a red-black tree when a bucket grows past a threshold (if keys are comparable). Resizes (doubles) when size exceeds capacity × load factor (0.75 default), rehashing entries. Average O(1).
2. **What breaks if a key's `hashCode` changes after insertion?** The entry sits in the wrong bucket; `get` won't find it and you can insert a duplicate. Keys must be immutable: records, `String`, enums.
3. **`TreeMap` vs `HashMap` for an order book?** `TreeMap`: sorted levels, best price in O(log n), range queries (`headMap` for liquidity up to a limit). `HashMap` would need a sort on every read.
4. **Why `ArrayDeque` over `LinkedList` for a queue?** Contiguous array, no per-node allocation, better cache locality, less GC. Both are O(1) at the ends.
5. **Top-K out of 10 million trades?** Min-heap of size K: O(n log K) time, O(K) memory, single pass, works on a stream of data. Sorting is O(n log n) and needs everything in memory.
6. **Why is iterating a `PriorityQueue` not sorted?** It's a binary heap stored in an array: only the root is guaranteed to be the minimum. Poll repeatedly for sorted order.
7. **`Comparator.comparing(a).thenComparing(b).reversed()` - what does it sort?** Descending by `a`, then descending by `b`. To reverse only `b`: `thenComparing(b, Comparator.reverseOrder())`.
8. **Two `BigDecimal` keys `2.0` and `2.00`: how many entries in a `HashMap` vs a `TreeMap`?** Two vs one: `HashMap` uses `equals`/`hashCode` (scale-sensitive); `TreeMap` uses `compareTo`.
9. **How would you implement an LRU cache quickly?** `LinkedHashMap` with `accessOrder=true` and `removeEldestEntry`. Not thread-safe; for concurrency use a library cache (e.g. Caffeine) rather than wrapping in `synchronized`.
10. **Sliding-window maximum in O(n)?** Monotonic `ArrayDeque` of indices with decreasing values; each index is pushed and popped at most once.
