package com.acme.invest.syntax.collections;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * Collections cheat sheet in the Acme Invest domain.
 * HashMap idioms, TreeMap price levels, PriorityQueue top-k, ArrayDeque stack/queue/sliding window,
 * Comparator chaining, LinkedHashMap LRU, EnumMap.
 */
public class CollectionsDemo {

    enum Side { BUY, SELL }
    record Trade(String tradeId, String accountId, String isin, Side side, long qty, BigDecimal price, long ts) {
        long signedQty() { return side == Side.BUY ? qty : -qty; }
        BigDecimal notional() { return price.multiply(BigDecimal.valueOf(qty)); }
    }

    static final List<Trade> TRADES = List.of(
            new Trade("T1", "ACC-1", "AAPL", Side.BUY, 10, new BigDecimal("187.50"), 1),
            new Trade("T2", "ACC-1", "MSFT", Side.BUY, 5, new BigDecimal("415.10"), 2),
            new Trade("T3", "ACC-2", "AAPL", Side.BUY, 20, new BigDecimal("187.40"), 3),
            new Trade("T4", "ACC-1", "AAPL", Side.SELL, 4, new BigDecimal("188.00"), 4),
            new Trade("T5", "ACC-3", "NVDA", Side.BUY, 50, new BigDecimal("120.00"), 5),
            new Trade("T6", "ACC-2", "MSFT", Side.SELL, 1, new BigDecimal("416.00"), 6));

    // ------------------------------------------------------------------ HashMap idioms
    static void hashMapIdioms() {
        System.out.println("== HashMap idioms");
        // merge: "add to the existing value or insert". The classic counter / accumulator.
        Map<String, Long> netQtyByIsin = new HashMap<>();
        for (Trade t : TRADES) {
            netQtyByIsin.merge(t.isin(), t.signedQty(), Long::sum);
        }
        // BigDecimal accumulation with merge
        Map<String, BigDecimal> notionalByAccount = new TreeMap<>(); // TreeMap -> sorted, stable print
        for (Trade t : TRADES) {
            notionalByAccount.merge(t.accountId(), t.notional(), BigDecimal::add);
        }
        // computeIfAbsent: "multimap" - get the bucket, creating it if missing.
        Map<String, List<String>> tradeIdsByAccount = new TreeMap<>();
        for (Trade t : TRADES) {
            tradeIdsByAccount.computeIfAbsent(t.accountId(), k -> new ArrayList<>()).add(t.tradeId());
        }
        // getOrDefault: read with a default WITHOUT inserting.
        long tslaQty = netQtyByIsin.getOrDefault("TSLA", 0L);

        System.out.println(new TreeMap<>(netQtyByIsin));
        System.out.println(notionalByAccount);
        System.out.println(tradeIdsByAccount);
        System.out.println("TSLA=" + tslaQty);

        // merge with a remapping function returning null REMOVES the entry: neat for "position closed".
        Map<String, Long> pos = new HashMap<>(Map.of("AAPL", 4L));
        pos.merge("AAPL", -4L, (oldV, delta) -> oldV + delta == 0 ? null : oldV + delta);
        System.out.println("after closing AAPL: " + pos);

        // compute / computeIfPresent / putIfAbsent
        Map<String, Integer> openOrders = new HashMap<>();
        openOrders.putIfAbsent("ACC-1", 0);
        openOrders.compute("ACC-1", (k, v) -> v == null ? 1 : v + 1);
        openOrders.computeIfPresent("ACC-1", (k, v) -> v - 1 == 0 ? null : v - 1); // null -> removed
        System.out.println("openOrders=" + openOrders);

        // Iterate entries, never keySet()+get() (two lookups per key).
        // Do NOT modify a HashMap while iterating it (ConcurrentModificationException); use removeIf:
        Map<String, Long> m = new HashMap<>(Map.of("A", 0L, "B", 3L));
        m.entrySet().removeIf(e -> e.getValue() == 0L);
        System.out.println(m);
    }

    // ------------------------------------------------------------------ TreeMap: price levels
    static void treeMapPriceLevels() {
        System.out.println("== TreeMap price levels");
        // Bids: best = HIGHEST price -> reverse order. Asks: best = LOWEST price -> natural order.
        // BigDecimal keys: TreeMap uses compareTo, so 187.5 and 187.50 are the SAME level (HashMap would not!).
        NavigableMap<BigDecimal, Long> bids = new TreeMap<>(Comparator.reverseOrder());
        NavigableMap<BigDecimal, Long> asks = new TreeMap<>();
        bids.merge(new BigDecimal("187.40"), 300L, Long::sum);
        bids.merge(new BigDecimal("187.45"), 100L, Long::sum);
        bids.merge(new BigDecimal("187.4"), 50L, Long::sum);   // same level as 187.40 in a TreeMap
        asks.merge(new BigDecimal("187.55"), 200L, Long::sum);
        asks.merge(new BigDecimal("187.60"), 500L, Long::sum);

        System.out.println("best bid " + bids.firstEntry() + ", best ask " + asks.firstEntry());
        System.out.println("bids " + bids);
        BigDecimal spread = asks.firstKey().subtract(bids.firstKey());
        System.out.println("spread " + spread);

        // Navigation: floor/ceiling/higher/lower, head/tail views. All O(log n).
        NavigableMap<BigDecimal, Long> asksAsc = asks;
        System.out.println("ask level <= 187.58: " + asksAsc.floorKey(new BigDecimal("187.58")));
        System.out.println("ask level >= 187.58: " + asksAsc.ceilingKey(new BigDecimal("187.58")));
        // Liquidity available for a BUY limit at 187.60: all asks <= 187.60
        long liquidity = asksAsc.headMap(new BigDecimal("187.60"), true).values().stream().mapToLong(Long::longValue).sum();
        System.out.println("liquidity up to 187.60: " + liquidity);
        // pollFirstEntry removes the best level (e.g. after it is fully consumed).
        System.out.println("consumed " + asks.pollFirstEntry() + ", new best ask " + asks.firstKey());
    }

    // ------------------------------------------------------------------ PriorityQueue
    static void priorityQueues() {
        System.out.println("== PriorityQueue");
        // Top-K largest trades by notional: keep a MIN-heap of size K. O(n log k) instead of sorting O(n log n).
        int k = 3;
        PriorityQueue<Trade> minHeap = new PriorityQueue<>(Comparator.comparing(Trade::notional));
        for (Trade t : TRADES) {
            minHeap.offer(t);
            if (minHeap.size() > k) minHeap.poll(); // evict the smallest
        }
        List<String> topK = new ArrayList<>();
        while (!minHeap.isEmpty()) topK.add(minHeap.poll().tradeId()); // poll gives ascending order
        System.out.println("top3 by notional (asc): " + topK);

        // Max-heap: reverse the comparator. Order queue with price-time priority for BUY orders:
        record Bid(String orderId, BigDecimal price, long ts) {}
        PriorityQueue<Bid> buyQueue = new PriorityQueue<>(
                Comparator.comparing(Bid::price).reversed()   // highest price first
                        .thenComparingLong(Bid::ts));          // then earliest
        buyQueue.add(new Bid("B1", new BigDecimal("10.00"), 3));
        buyQueue.add(new Bid("B2", new BigDecimal("10.05"), 5));
        buyQueue.add(new Bid("B3", new BigDecimal("10.05"), 1));
        StringBuilder sb = new StringBuilder();
        while (!buyQueue.isEmpty()) sb.append(buyQueue.poll().orderId()).append(' ');
        System.out.println("price-time priority: " + sb.toString().strip());
        // PITFALL: iterating a PriorityQueue (for-each, toString, stream) is NOT in priority order.
        // Only poll()/peek() respect the order. peek = O(1), offer/poll = O(log n), remove(Object) = O(n).
    }

    // ------------------------------------------------------------------ ArrayDeque
    static void arrayDeques() {
        System.out.println("== ArrayDeque");
        // As a STACK (prefer over java.util.Stack, which is synchronized and extends Vector)
        Deque<String> undo = new ArrayDeque<>();
        undo.push("place O-1");
        undo.push("amend O-1");
        System.out.println("undo " + undo.pop() + ", then " + undo.peek());

        // As a FIFO QUEUE (prefer over LinkedList: better cache locality, no node allocation)
        Deque<String> fifo = new ArrayDeque<>();
        fifo.offer("O-1");
        fifo.offer("O-2");
        System.out.println("process " + fifo.poll() + ", then " + fifo.peek());
        // ArrayDeque does NOT accept null elements (NPE). poll()/peek() return null when empty, pop() throws.

        // Sliding window: max price over the last 3 ticks with a monotonic deque. O(n) total.
        int[] ticks = {101, 103, 102, 99, 104, 100, 98};
        int w = 3;
        Deque<Integer> idx = new ArrayDeque<>(); // indices, prices decreasing from head to tail
        List<Integer> maxes = new ArrayList<>();
        for (int i = 0; i < ticks.length; i++) {
            while (!idx.isEmpty() && idx.peekFirst() <= i - w) idx.pollFirst();           // out of window
            while (!idx.isEmpty() && ticks[idx.peekLast()] <= ticks[i]) idx.pollLast();   // dominated
            idx.offerLast(i);
            if (i >= w - 1) maxes.add(ticks[idx.peekFirst()]);
        }
        System.out.println("rolling max(3): " + maxes);
    }

    // ------------------------------------------------------------------ Comparator chaining
    static void comparators() {
        System.out.println("== Comparator chaining");
        List<Trade> sorted = new ArrayList<>(TRADES);
        sorted.sort(Comparator.comparing(Trade::accountId)
                .thenComparing(Trade::notional, Comparator.reverseOrder()) // per-key reverse, NOT .reversed()
                .thenComparingLong(Trade::ts));
        System.out.println(ids(sorted));

        // PITFALL: .reversed() at the end reverses the WHOLE chain built so far.
        List<Trade> wrong = new ArrayList<>(TRADES);
        wrong.sort(Comparator.comparing(Trade::accountId).thenComparing(Trade::notional).reversed());
        System.out.println(ids(wrong)); // accounts are now DESC too

        // Lambda type inference PITFALL: comparing(t -> t.accountId()).reversed() does not compile
        // (t is inferred as Object). Fix: method reference, or Comparator.comparing((Trade t) -> t.accountId()).

        // Nulls: wrap with nullsFirst/nullsLast or compare() throws NPE.
        List<String> venues = new ArrayList<>(java.util.Arrays.asList("XNYS", null, "XETR"));
        venues.sort(Comparator.nullsLast(Comparator.naturalOrder()));
        System.out.println(venues);

        // Never write (a, b) -> a.qty - b.qty on ints/longs: overflow. Use Integer.compare / Long.compare.
        System.out.println(Integer.compare(Integer.MIN_VALUE, 1) + " vs buggy " + Integer.signum(Integer.MIN_VALUE - 1));
    }

    static String ids(List<Trade> trades) {
        return String.join(" ", trades.stream().map(Trade::tradeId).toList());
    }

    // ------------------------------------------------------------------ LinkedHashMap LRU, EnumMap
    static void lruAndEnumMap() {
        System.out.println("== LinkedHashMap LRU / EnumMap");
        // Small LRU cache of last quotes: accessOrder=true + removeEldestEntry.
        Map<String, BigDecimal> lru = new LinkedHashMap<>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, BigDecimal> eldest) {
                return size() > 2;
            }
        };
        lru.put("AAPL", new BigDecimal("187.50"));
        lru.put("MSFT", new BigDecimal("415.10"));
        lru.get("AAPL");                          // touch AAPL -> MSFT becomes eldest
        lru.put("NVDA", new BigDecimal("120.00")); // evicts MSFT
        System.out.println(lru.keySet());

        // EnumMap: array-backed, ordered by enum ordinal, fastest map for enum keys.
        Map<Side, Long> qtyBySide = new EnumMap<>(Side.class);
        TRADES.forEach(t -> qtyBySide.merge(t.side(), t.qty(), Long::sum));
        System.out.println(qtyBySide);
    }

    public static void main(String[] args) {
        hashMapIdioms();
        treeMapPriceLevels();
        priorityQueues();
        arrayDeques();
        comparators();
        lruAndEnumMap();
    }
}

/* Expected output:
== HashMap idioms
{AAPL=26, MSFT=4, NVDA=50}
{ACC-1=4702.50, ACC-2=4164.00, ACC-3=6000.00}
{ACC-1=[T1, T2, T4], ACC-2=[T3, T6], ACC-3=[T5]}
TSLA=0
after closing AAPL: {}
openOrders={}
{B=3}
== TreeMap price levels
best bid 187.45=100, best ask 187.55=200
bids {187.45=100, 187.40=350}
spread 0.10
ask level <= 187.58: 187.55
ask level >= 187.58: 187.60
liquidity up to 187.60: 700
consumed 187.55=200, new best ask 187.60
== PriorityQueue
top3 by notional (asc): [T2, T3, T5]
price-time priority: B3 B2 B1
== ArrayDeque
undo amend O-1, then place O-1
process O-1, then O-2
rolling max(3): [103, 103, 104, 104, 104]
== Comparator chaining
T2 T1 T4 T3 T6 T5
T5 T3 T6 T2 T1 T4
[XETR, XNYS, null]
-1 vs buggy 1
== LinkedHashMap LRU / EnumMap
[AAPL, NVDA]
{BUY=85, SELL=5}
*/
