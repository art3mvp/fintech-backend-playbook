package com.acme.invest.syntax.streams;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * Intermediate and terminal stream operations, Acme Invest domain.
 * Pipeline = source -> zero or more LAZY intermediate ops -> exactly ONE terminal op (triggers execution).
 */
public class StreamOperationsDemo {

    enum Side { BUY, SELL }
    enum Status { NEW, FILLED, CANCELLED, REJECTED }

    record Fill(String fillId, long qty, BigDecimal price) {}
    record Order(String orderId, String accountId, String isin, Side side, long qty, BigDecimal limitPrice,
                 Status status, List<Fill> fills) {
        BigDecimal notional() { return limitPrice.multiply(BigDecimal.valueOf(qty)); }
    }

    static final List<Order> ORDERS = List.of(
            new Order("O1", "ACC-1", "US0378331005", Side.BUY, 10, new BigDecimal("187.50"), Status.FILLED,
                    List.of(new Fill("F1", 4, new BigDecimal("187.45")), new Fill("F2", 6, new BigDecimal("187.50")))),
            new Order("O2", "ACC-1", "US5949181045", Side.BUY, 5, new BigDecimal("415.00"), Status.NEW, List.of()),
            new Order("O3", "ACC-2", "US0378331005", Side.SELL, 20, new BigDecimal("188.00"), Status.FILLED,
                    List.of(new Fill("F3", 20, new BigDecimal("188.00")))),
            new Order("O4", "ACC-3", "US67066G1040", Side.BUY, 50, new BigDecimal("120.00"), Status.REJECTED, List.of()),
            new Order("O5", "ACC-2", "US5949181045", Side.SELL, 2, new BigDecimal("416.00"), Status.CANCELLED, List.of()));

    public static void main(String[] args) {
        // ---------------------------------------------------------------- filter / map / toList
        List<String> filledIds = ORDERS.stream()
                .filter(o -> o.status() == Status.FILLED)
                .map(Order::orderId)
                .toList();
        System.out.println("filled: " + filledIds);

        // ---------------------------------------------------------------- flatMap: one-to-many
        // Every fill across all orders. flatMap takes a Function<T, Stream<R>>.
        List<String> allFills = ORDERS.stream()
                .flatMap(o -> o.fills().stream())
                .map(Fill::fillId)
                .toList();
        System.out.println("fills: " + allFills);

        // ---------------------------------------------------------------- mapMulti (Java 16)
        // Imperative "push" alternative to flatMap: avoids creating a Stream per element.
        // Good when each element produces 0..few outputs. Explicit type witness <String> is often needed.
        List<String> fillLabels = ORDERS.stream()
                .<String>mapMulti((o, downstream) -> {
                    for (Fill f : o.fills()) downstream.accept(o.orderId() + "/" + f.fillId());
                })
                .toList();
        System.out.println("mapMulti: " + fillLabels);

        // ---------------------------------------------------------------- distinct / sorted / limit / skip
        List<String> isins = ORDERS.stream().map(Order::isin).distinct().sorted().toList(); // distinct uses equals/hashCode
        System.out.println("distinct isins: " + isins);

        List<String> top2ByNotional = ORDERS.stream()
                .sorted(Comparator.comparing(Order::notional).reversed())
                .limit(2)                                  // short-circuiting
                .map(o -> o.orderId() + "=" + o.notional())
                .toList();
        System.out.println("top2 notional: " + top2ByNotional);

        // Pagination: skip(page * size).limit(size) - only after a deterministic sort.
        int page = 1, size = 2;
        System.out.println("page 1: " + ORDERS.stream().map(Order::orderId).sorted()
                .skip((long) page * size).limit(size).toList());

        // ---------------------------------------------------------------- takeWhile / dropWhile (Java 9)
        // On an ORDERED, SORTED stream: stop at the first element failing the predicate (unlike filter).
        // Ask ladder ascending: take levels while price <= my limit.
        List<BigDecimal> askLadder = List.of(new BigDecimal("10.01"), new BigDecimal("10.02"),
                new BigDecimal("10.05"), new BigDecimal("10.03")); // last one is out of order on purpose
        BigDecimal limit = new BigDecimal("10.02");
        System.out.println("takeWhile <= 10.02: " + askLadder.stream().takeWhile(p -> p.compareTo(limit) <= 0).toList());
        System.out.println("filter    <= 10.02: " + askLadder.stream().filter(p -> p.compareTo(limit) <= 0).toList());
        System.out.println("dropWhile <= 10.02: " + askLadder.stream().dropWhile(p -> p.compareTo(limit) <= 0).toList());

        // ---------------------------------------------------------------- matching / finding
        boolean anyRejected = ORDERS.stream().anyMatch(o -> o.status() == Status.REJECTED);
        boolean allPositive = ORDERS.stream().allMatch(o -> o.qty() > 0);
        boolean noneFromAcc9 = ORDERS.stream().noneMatch(o -> o.accountId().equals("ACC-9"));
        Optional<Order> firstSell = ORDERS.stream().filter(o -> o.side() == Side.SELL).findFirst();
        System.out.println(anyRejected + " " + allPositive + " " + noneFromAcc9 + " " + firstSell.map(Order::orderId).orElse("-"));
        // allMatch on an EMPTY stream is true (vacuous truth); anyMatch on empty is false.
        System.out.println("empty allMatch=" + Stream.<Order>empty().allMatch(o -> false));

        // ---------------------------------------------------------------- min / max / count
        Optional<Order> biggest = ORDERS.stream().max(Comparator.comparingLong(Order::qty));
        System.out.println("max qty: " + biggest.orElseThrow().orderId() + ", count BUY: "
                + ORDERS.stream().filter(o -> o.side() == Side.BUY).count());

        // ---------------------------------------------------------------- reduce: 3 forms
        // (1) identity + accumulator: BigDecimal sum. THE way to sum money (there is no BigDecimal "sum()").
        BigDecimal totalFilledNotional = ORDERS.stream()
                .flatMap(o -> o.fills().stream())
                .map(f -> f.price().multiply(BigDecimal.valueOf(f.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        System.out.println("filled notional: " + totalFilledNotional);
        // (2) accumulator only -> Optional (stream may be empty)
        Optional<BigDecimal> maxPrice = ORDERS.stream().map(Order::limitPrice).reduce(BigDecimal::max);
        System.out.println("max limit: " + maxPrice.orElseThrow());
        // (3) identity + accumulator + combiner: when the result type differs from the element type.
        //     The combiner is only used for parallel streams, but must still be correct.
        long totalQty = ORDERS.stream().reduce(0L, (acc, o) -> acc + o.qty(), Long::sum);
        System.out.println("total qty: " + totalQty);
        // Average fill price (VWAP) of O1 with BigDecimal: sum(p*q)/sum(q), explicit scale + rounding.
        Order o1 = ORDERS.get(0);
        BigDecimal pq = o1.fills().stream().map(f -> f.price().multiply(BigDecimal.valueOf(f.qty()))).reduce(BigDecimal.ZERO, BigDecimal::add);
        long q = o1.fills().stream().mapToLong(Fill::qty).sum();
        System.out.println("O1 VWAP: " + pq.divide(BigDecimal.valueOf(q), 4, RoundingMode.HALF_EVEN));

        // ---------------------------------------------------------------- primitive streams
        // IntStream/LongStream avoid boxing and give sum/average/summaryStatistics.
        long sumQty = ORDERS.stream().mapToLong(Order::qty).sum();
        double avgQty = ORDERS.stream().mapToLong(Order::qty).average().orElse(0);
        IntSummaryStatistics stats = ORDERS.stream().mapToInt(o -> (int) o.qty()).summaryStatistics();
        System.out.println(sumQty + " " + avgQty + " " + stats);

        // Ranges: replace index loops. range is [start, end), rangeClosed is [start, end].
        System.out.println(IntStream.range(0, 5).boxed().toList() + " " + IntStream.rangeClosed(1, 5).sum());
        // Index-aware processing: IntStream over indices (streams have no built-in zipWithIndex).
        System.out.println(IntStream.range(0, ORDERS.size())
                .mapToObj(i -> (i + 1) + "." + ORDERS.get(i).orderId())
                .toList());
        // Arrays: Arrays.stream(int[]) gives IntStream; boxed() to get Stream<Integer> for collectors.
        int[] lots = {100, 200, 50};
        System.out.println(Arrays.stream(lots).max().getAsInt() + " " + Arrays.stream(lots).boxed().sorted(Comparator.reverseOrder()).toList());
        // Sum of longs that may overflow int: use LongStream / mapToLong, not mapToInt.
        System.out.println(LongStream.of(Integer.MAX_VALUE, 1).sum());

        // ---------------------------------------------------------------- generating streams
        // Stream.iterate(seed, hasNext, next) (Java 9): a for-loop as a stream. Compound 5% p.a. for 3 years.
        List<BigDecimal> balances = Stream.iterate(new BigDecimal("1000.00"),
                        b -> b.compareTo(new BigDecimal("1200")) < 0,
                        b -> b.multiply(new BigDecimal("1.05")).setScale(2, RoundingMode.HALF_EVEN))
                .toList();
        System.out.println("compounding: " + balances); // 1157.625 -> 1157.62 with HALF_EVEN (HALF_UP gives .63)
        // Infinite iterate + limit: next 3 order ids.
        System.out.println(Stream.iterate(1, i -> i + 1).limit(3).map("O-%03d"::formatted).toList());
        // Stream.ofNullable (Java 9): 0 or 1 element, nice inside flatMap.
        String maybeVenue = null;
        System.out.println(Stream.ofNullable(maybeVenue).count());
        // Concatenate two streams.
        System.out.println(Stream.concat(Stream.of("XNAS"), Stream.of("XETR")).toList());

        // ---------------------------------------------------------------- forEach vs peek
        // peek is for debugging only. forEach is a terminal op for side effects (logging, publishing).
        Consumer<Order> publish = o -> System.out.println("publish orders.v1 " + o.orderId());
        ORDERS.stream().filter(o -> o.status() == Status.NEW).forEach(publish);
    }
}

/* Expected output:
filled: [O1, O3]
fills: [F1, F2, F3]
mapMulti: [O1/F1, O1/F2, O3/F3]
distinct isins: [US0378331005, US5949181045, US67066G1040]
top2 notional: [O4=6000.00, O3=3760.00]
page 1: [O3, O4]
takeWhile <= 10.02: [10.01, 10.02]
filter    <= 10.02: [10.01, 10.02]
dropWhile <= 10.02: [10.05, 10.03]
true true true O3
empty allMatch=true
max qty: O4, count BUY: 3
filled notional: 5634.80
max limit: 416.00
total qty: 87
O1 VWAP: 187.4800
87 17.4 IntSummaryStatistics{count=5, sum=87, min=2, average=17.400000, max=50}
[0, 1, 2, 3, 4] 15
[1.O1, 2.O2, 3.O3, 4.O4, 5.O5]
200 [200, 100, 50]
2147483648
compounding: [1000.00, 1050.00, 1102.50, 1157.62]
[O-001, O-002, O-003]
0
[XNAS, XETR]
publish orders.v1 O2
*/
