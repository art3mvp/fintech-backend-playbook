package com.acme.invest.syntax.streams;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.IntStream;

import static java.util.stream.Collectors.*;

/**
 * The same 14 tasks written as a loop and as a stream, checked to give the same result.
 * Verdict per task: STREAM (prefer), LOOP (prefer), or EITHER.
 *
 * Rule of thumb said out loud in an interview:
 *  - Stream when the task is a TRANSFORMATION/AGGREGATION of a collection (filter-map-collect, group, sum).
 *  - Loop when you need: the previous element or an index-carried state, early exit with complex control flow,
 *    mutation of several variables at once, checked exceptions, or when the stream needs contortions.
 */
public class LoopVsStream {

    enum Side { BUY, SELL }
    enum Status { NEW, FILLED, CANCELLED, REJECTED }

    record Order(String orderId, String accountId, String isin, Side side, long qty, BigDecimal price, Status status) {
        BigDecimal notional() { return price.multiply(BigDecimal.valueOf(qty)); }
        long signedQty() { return side == Side.BUY ? qty : -qty; }
    }

    record PositionKey(String accountId, String isin) {}

    static final List<Order> ORDERS = List.of(
            new Order("O1", "ACC-1", "AAPL", Side.BUY, 10, new BigDecimal("187.50"), Status.FILLED),
            new Order("O2", "ACC-1", "MSFT", Side.BUY, 5, new BigDecimal("415.10"), Status.NEW),
            new Order("O3", "ACC-2", "AAPL", Side.SELL, 20, new BigDecimal("188.00"), Status.FILLED),
            new Order("O4", "ACC-3", "SAP", Side.BUY, 50, new BigDecimal("120.00"), Status.REJECTED),
            new Order("O5", "ACC-2", "MSFT", Side.SELL, 2, new BigDecimal("416.00"), Status.CANCELLED),
            new Order("O6", "ACC-1", "AAPL", Side.SELL, 4, new BigDecimal("189.00"), Status.FILLED));

    static final Map<String, String> VERDICTS = new java.util.LinkedHashMap<>();

    static void check(int n, String name, Object loop, Object stream, String verdict) {
        if (!Objects.equals(loop, stream)) throw new AssertionError(name + ": " + loop + " != " + stream);
        VERDICTS.put(String.format("%2d %-28s", n, name), verdict);
        System.out.println(String.format("%2d %-28s %s", n, name, stream));
    }

    public static void main(String[] args) {
        // 1. Filter + map --------------------------------------------------------------------------------
        List<String> l1 = new ArrayList<>();
        for (Order o : ORDERS) {
            if (o.status() == Status.FILLED) l1.add(o.orderId());
        }
        List<String> s1 = ORDERS.stream().filter(o -> o.status() == Status.FILLED).map(Order::orderId).toList();
        check(1, "filled order ids", l1, s1, "STREAM: declarative, no mutable accumulator");

        // 2. BigDecimal sum ------------------------------------------------------------------------------
        BigDecimal l2 = BigDecimal.ZERO;
        for (Order o : ORDERS) {
            if (o.side() == Side.BUY) l2 = l2.add(o.notional()); // reassign: BigDecimal is immutable
        }
        BigDecimal s2 = ORDERS.stream().filter(o -> o.side() == Side.BUY).map(Order::notional)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        check(2, "BUY notional", l2, s2, "STREAM: map + reduce(ZERO, add)");

        // 3. Count per status ----------------------------------------------------------------------------
        Map<Status, Long> l3 = new TreeMap<>();
        for (Order o : ORDERS) l3.merge(o.status(), 1L, Long::sum);
        Map<Status, Long> s3 = ORDERS.stream().collect(groupingBy(Order::status, TreeMap::new, counting()));
        check(3, "count per status", l3, s3, "STREAM: groupingBy + counting");

        // 4. Group by isin -------------------------------------------------------------------------------
        Map<String, List<String>> l4 = new TreeMap<>();
        for (Order o : ORDERS) l4.computeIfAbsent(o.isin(), k -> new ArrayList<>()).add(o.orderId());
        Map<String, List<String>> s4 = ORDERS.stream()
                .collect(groupingBy(Order::isin, TreeMap::new, mapping(Order::orderId, toList())));
        check(4, "order ids by isin", l4, s4, "EITHER: computeIfAbsent loop is just as clear");

        // 5. Net position per (account, isin), filled only -----------------------------------------------
        Comparator<PositionKey> byKey = Comparator.comparing(PositionKey::accountId).thenComparing(PositionKey::isin);
        Map<PositionKey, Long> l5 = new TreeMap<>(byKey); // sorted only so the printout is stable
        for (Order o : ORDERS) {
            if (o.status() != Status.FILLED) continue;
            l5.merge(new PositionKey(o.accountId(), o.isin()), o.signedQty(), Long::sum);
        }
        Map<PositionKey, Long> s5 = ORDERS.stream().filter(o -> o.status() == Status.FILLED)
                .collect(groupingBy(o -> new PositionKey(o.accountId(), o.isin()), () -> new TreeMap<>(byKey),
                        summingLong(Order::signedQty)));
        check(5, "net position", l5, s5, "STREAM: grouping + summing reads like the spec");

        // 6. Max by notional -----------------------------------------------------------------------------
        Order l6 = null;
        for (Order o : ORDERS) {
            if (l6 == null || o.notional().compareTo(l6.notional()) > 0) l6 = o;
        }
        Optional<Order> s6 = ORDERS.stream().max(Comparator.comparing(Order::notional));
        check(6, "largest order", l6.orderId(), s6.map(Order::orderId).orElseThrow(),
                "STREAM: max(comparator); loop needs null handling");

        // 7. Any rejected? (early exit) ------------------------------------------------------------------
        boolean l7 = false;
        for (Order o : ORDERS) {
            if (o.status() == Status.REJECTED) { l7 = true; break; }
        }
        boolean s7 = ORDERS.stream().anyMatch(o -> o.status() == Status.REJECTED);
        check(7, "any rejected", l7, s7, "STREAM: anyMatch short-circuits like break");

        // 8. Top 2 by notional ---------------------------------------------------------------------------
        List<Order> copy = new ArrayList<>(ORDERS);
        copy.sort(Comparator.comparing(Order::notional).reversed());
        List<String> l8 = new ArrayList<>();
        for (int i = 0; i < Math.min(2, copy.size()); i++) l8.add(copy.get(i).orderId());
        List<String> s8 = ORDERS.stream().sorted(Comparator.comparing(Order::notional).reversed())
                .limit(2).map(Order::orderId).toList();
        check(8, "top 2 by notional", l8, s8, "STREAM: sorted + limit; no defensive copy needed");

        // 9. Index of first order above a notional threshold ---------------------------------------------
        BigDecimal threshold = new BigDecimal("3000");
        int l9 = -1;
        for (int i = 0; i < ORDERS.size(); i++) {
            if (ORDERS.get(i).notional().compareTo(threshold) > 0) { l9 = i; break; }
        }
        OptionalInt s9 = IntStream.range(0, ORDERS.size())
                .filter(i -> ORDERS.get(i).notional().compareTo(threshold) > 0).findFirst();
        check(9, "first index > 3000", l9, s9.orElse(-1), "LOOP: index-based work is a for loop's job");

        // 10. Running cash balance (prefix sum) -----------------------------------------------------------
        // Cash moves: BUY filled = -notional, SELL filled = +notional, starting cash 10,000.
        List<BigDecimal> l10 = new ArrayList<>();
        BigDecimal cash = new BigDecimal("10000.00");
        for (Order o : ORDERS) {
            if (o.status() != Status.FILLED) continue;
            cash = o.side() == Side.BUY ? cash.subtract(o.notional()) : cash.add(o.notional());
            l10.add(cash);
        }
        // Stream version needs a mutable holder: a smell. It only works because the stream is sequential.
        BigDecimal[] holder = {new BigDecimal("10000.00")};
        List<BigDecimal> s10 = ORDERS.stream().filter(o -> o.status() == Status.FILLED)
                .map(o -> holder[0] = o.side() == Side.BUY ? holder[0].subtract(o.notional()) : holder[0].add(o.notional()))
                .toList();
        check(10, "running cash balance", l10, s10, "LOOP: stateful scan; stream needs a side-effecting holder");

        // 11. Price change between consecutive AAPL fills (needs the previous element) -------------------
        List<BigDecimal> aapl = ORDERS.stream().filter(o -> o.isin().equals("AAPL")).map(Order::price).toList();
        List<BigDecimal> l11 = new ArrayList<>();
        for (int i = 1; i < aapl.size(); i++) l11.add(aapl.get(i).subtract(aapl.get(i - 1)));
        List<BigDecimal> s11 = IntStream.range(1, aapl.size()).mapToObj(i -> aapl.get(i).subtract(aapl.get(i - 1))).toList();
        check(11, "consecutive price deltas", l11, s11, "EITHER: index stream works, loop is more obvious");

        // 12. Distinct isins keeping first-seen order -----------------------------------------------------
        Set<String> l12 = new LinkedHashSet<>();
        for (Order o : ORDERS) l12.add(o.isin());
        List<String> s12 = ORDERS.stream().map(Order::isin).distinct().toList(); // distinct keeps encounter order
        check(12, "distinct isins in order", new ArrayList<>(l12), s12, "STREAM: distinct() is order-preserving");

        // 13. Two-sum: two orders whose quantities add up to a target (classic interview) ----------------
        long target = 14;
        String l13 = null;
        Map<Long, String> seen = new HashMap<>();
        for (Order o : ORDERS) {
            String match = seen.get(target - o.qty());
            if (match != null) { l13 = match + "+" + o.orderId(); break; }
            seen.put(o.qty(), o.orderId());
        }
        // Stream version: O(n^2) nested streams, or a stateful lambda. Neither is better.
        String s13 = IntStream.range(0, ORDERS.size()).boxed()
                .flatMap(j -> IntStream.range(0, j).filter(i -> ORDERS.get(i).qty() + ORDERS.get(j).qty() == target)
                        .mapToObj(i -> ORDERS.get(i).orderId() + "+" + ORDERS.get(j).orderId()))
                .findFirst().orElse(null);
        check(13, "two-sum on quantity", l13, s13, "LOOP: hash-map single pass O(n); stream version is O(n^2)");

        // 14. Join: enrich orders with a price lookup and compute P&L vs last price -------------------------
        Map<String, BigDecimal> lastPx = Map.of("AAPL", new BigDecimal("190.00"), "MSFT", new BigDecimal("410.00"),
                "SAP", new BigDecimal("121.00"));
        Map<String, BigDecimal> l14 = new TreeMap<>();
        for (Order o : ORDERS) {
            if (o.status() != Status.FILLED) continue;
            BigDecimal pnl = lastPx.get(o.isin()).subtract(o.price()).multiply(BigDecimal.valueOf(o.signedQty()));
            l14.merge(o.accountId(), pnl, BigDecimal::add);
        }
        Map<String, BigDecimal> s14 = ORDERS.stream().filter(o -> o.status() == Status.FILLED)
                .collect(groupingBy(Order::accountId, TreeMap::new, reducing(BigDecimal.ZERO,
                        o -> lastPx.get(o.isin()).subtract(o.price()).multiply(BigDecimal.valueOf(o.signedQty())),
                        BigDecimal::add)));
        check(14, "unrealised P&L by account", l14, s14, "EITHER: stream fine; extract the lambda to a method");

        // 15. Validate and stop at the first error with a descriptive message ------------------------------
        String l15 = "OK";
        for (Order o : ORDERS) {
            if (o.status() == Status.REJECTED) { l15 = "order " + o.orderId() + " rejected"; break; }
            if (o.qty() <= 0) { l15 = "order " + o.orderId() + " has qty <= 0"; break; }
        }
        String s15 = ORDERS.stream()
                .map(o -> o.status() == Status.REJECTED ? "order " + o.orderId() + " rejected"
                        : o.qty() <= 0 ? "order " + o.orderId() + " has qty <= 0" : null)
                .filter(Objects::nonNull).findFirst().orElse("OK");
        check(15, "first validation error", l15, s15, "LOOP: multi-branch early exit reads better");

        System.out.println();
        VERDICTS.forEach((k, v) -> System.out.println(k + " -> " + v));
    }
}

/* Expected output:
 1 filled order ids             [O1, O3, O6]
 2 BUY notional                 9950.50
 3 count per status             {NEW=1, FILLED=3, CANCELLED=1, REJECTED=1}
 4 order ids by isin            {AAPL=[O1, O3, O6], MSFT=[O2, O5], SAP=[O4]}
 5 net position                 {PositionKey[accountId=ACC-1, isin=AAPL]=6, PositionKey[accountId=ACC-2, isin=AAPL]=-20}
 6 largest order                O4
 7 any rejected                 true
 8 top 2 by notional            [O4, O3]
 9 first index > 3000           2
10 running cash balance         [8125.00, 11885.00, 12641.00]
11 consecutive price deltas     [0.50, 1.00]
12 distinct isins in order      [AAPL, MSFT, SAP]
13 two-sum on quantity          O1+O6
14 unrealised P&L by account    {ACC-1=21.00, ACC-2=-40.00}
15 first validation error       order O4 rejected

 1 filled order ids             -> STREAM: declarative, no mutable accumulator
 2 BUY notional                 -> STREAM: map + reduce(ZERO, add)
 3 count per status             -> STREAM: groupingBy + counting
 4 order ids by isin            -> EITHER: computeIfAbsent loop is just as clear
 5 net position                 -> STREAM: grouping + summing reads like the spec
 6 largest order                -> STREAM: max(comparator); loop needs null handling
 7 any rejected                 -> STREAM: anyMatch short-circuits like break
 8 top 2 by notional            -> STREAM: sorted + limit; no defensive copy needed
 9 first index > 3000           -> LOOP: index-based work is a for loop's job
10 running cash balance         -> LOOP: stateful scan; stream needs a side-effecting holder
11 consecutive price deltas     -> EITHER: index stream works, loop is more obvious
12 distinct isins in order      -> STREAM: distinct() is order-preserving
13 two-sum on quantity          -> LOOP: hash-map single pass O(n); stream version is O(n^2)
14 unrealised P&L by account    -> EITHER: stream fine; extract the lambda to a method
15 first validation error       -> LOOP: multi-branch early exit reads better
*/
