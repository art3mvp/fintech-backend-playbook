package com.acme.invest.syntax.streams;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import static java.util.stream.Collectors.*;

/**
 * Every Collector you are likely to need in a live-coding round, on trades from executions.v1.
 * Static import of Collectors.* keeps pipelines short (groupingBy(..., counting())).
 */
public class CollectorsDemo {

    enum Side { BUY, SELL }
    record Trade(String tradeId, String accountId, String isin, Side side, long qty, BigDecimal price, String currency) {
        BigDecimal notional() { return price.multiply(BigDecimal.valueOf(qty)); }
        long signedQty() { return side == Side.BUY ? qty : -qty; }
    }

    static final List<Trade> TRADES = List.of(
            new Trade("T1", "ACC-1", "AAPL", Side.BUY, 10, new BigDecimal("187.50"), "USD"),
            new Trade("T2", "ACC-1", "MSFT", Side.BUY, 5, new BigDecimal("415.10"), "USD"),
            new Trade("T3", "ACC-2", "AAPL", Side.BUY, 20, new BigDecimal("187.40"), "USD"),
            new Trade("T4", "ACC-1", "AAPL", Side.SELL, 4, new BigDecimal("188.00"), "USD"),
            new Trade("T5", "ACC-3", "SAP", Side.BUY, 50, new BigDecimal("120.00"), "EUR"),
            new Trade("T6", "ACC-2", "MSFT", Side.SELL, 1, new BigDecimal("416.00"), "USD"),
            new Trade("T7", "ACC-3", "SAP", Side.BUY, 10, new BigDecimal("121.00"), "EUR"));

    // Composite key as a record: correct equals/hashCode for free. Better than "acc + '|' + isin".
    record PositionKey(String accountId, String isin) {}

    public static void main(String[] args) {
        // ------------------------------------------------------------ groupingBy basics
        // Default: HashMap<K, List<T>>. Unordered! Pass TreeMap::new when order matters (printing, tests).
        Map<String, List<String>> idsByIsin = TRADES.stream()
                .collect(groupingBy(Trade::isin, TreeMap::new, mapping(Trade::tradeId, toList())));
        System.out.println("1 " + idsByIsin);

        // counting() returns Long (boxed)
        Map<String, Long> tradesPerAccount = TRADES.stream()
                .collect(groupingBy(Trade::accountId, TreeMap::new, counting()));
        System.out.println("2 " + tradesPerAccount);

        // summingLong: net position per (account, isin)
        Map<PositionKey, Long> netQty = TRADES.stream()
                .collect(groupingBy(t -> new PositionKey(t.accountId(), t.isin()), summingLong(Trade::signedQty)));
        System.out.println("3 " + netQty.get(new PositionKey("ACC-1", "AAPL")));

        // BigDecimal sum per group: reducing(identity, mapper, op). There is no summingBigDecimal.
        Map<String, BigDecimal> notionalByCcy = TRADES.stream()
                .collect(groupingBy(Trade::currency, TreeMap::new,
                        reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add)));
        System.out.println("4 " + notionalByCcy);

        // Nested groupingBy: account -> isin -> net qty
        Map<String, Map<String, Long>> book = TRADES.stream()
                .collect(groupingBy(Trade::accountId, TreeMap::new,
                        groupingBy(Trade::isin, TreeMap::new, summingLong(Trade::signedQty))));
        System.out.println("5 " + book);

        // mapping + toSet / toCollection(TreeSet::new): distinct sorted isins per account
        Map<String, Set<String>> isinsPerAccount = TRADES.stream()
                .collect(groupingBy(Trade::accountId, TreeMap::new, mapping(Trade::isin, toCollection(TreeSet::new))));
        System.out.println("6 " + isinsPerAccount);

        // maxBy downstream gives Optional<T>; collectingAndThen unwraps it (safe: a group is never empty).
        Map<String, String> largestTradePerIsin = TRADES.stream()
                .collect(groupingBy(Trade::isin, TreeMap::new,
                        collectingAndThen(maxBy(Comparator.comparing(Trade::notional)), t -> t.orElseThrow().tradeId())));
        System.out.println("7 " + largestTradePerIsin);

        // filtering / flatMapping downstream (Java 9): unlike filter() BEFORE groupingBy, keys with zero matches still appear.
        Map<String, Long> sellsPerAccount = TRADES.stream()
                .collect(groupingBy(Trade::accountId, TreeMap::new, filtering(t -> t.side() == Side.SELL, counting())));
        System.out.println("8 " + sellsPerAccount);

        // averagingDouble returns Double: fine for quantities, NEVER for money.
        Map<String, Double> avgQty = TRADES.stream()
                .collect(groupingBy(Trade::isin, TreeMap::new, averagingLong(Trade::qty)));
        System.out.println("9 " + avgQty);

        // EnumMap supplier for enum keys
        Map<Side, Long> qtyBySide = TRADES.stream()
                .collect(groupingBy(Trade::side, () -> new EnumMap<>(Side.class), summingLong(Trade::qty)));
        System.out.println("10 " + qtyBySide);

        // ------------------------------------------------------------ partitioningBy
        // Always returns BOTH keys true/false (even if one side is empty). Accepts a downstream collector.
        Map<Boolean, List<String>> bigVsSmall = TRADES.stream()
                .collect(partitioningBy(t -> t.notional().compareTo(new BigDecimal("2000")) >= 0,
                        mapping(Trade::tradeId, toList())));
        System.out.println("11 " + bigVsSmall);
        Map<Boolean, Long> emptyPartition = TRADES.stream().collect(partitioningBy(t -> t.qty() > 1_000, counting()));
        System.out.println("12 " + emptyPartition);

        // ------------------------------------------------------------ toMap
        // (a) Unique keys -> plain toMap. Function.identity() maps to the element itself.
        Map<String, Trade> byId = TRADES.stream().collect(toMap(Trade::tradeId, Function.identity()));
        System.out.println("13 " + byId.get("T5").isin());
        // (b) Duplicate keys WITHOUT a merge function -> IllegalStateException at runtime.
        try {
            TRADES.stream().collect(toMap(Trade::isin, Trade::qty));
        } catch (IllegalStateException e) {
            System.out.println("14 " + e.getMessage().substring(0, e.getMessage().indexOf(" (")));
        }
        // (c) Merge function + TreeMap supplier: last traded price per isin, sorted by isin.
        Map<String, BigDecimal> lastPx = TRADES.stream()
                .collect(toMap(Trade::isin, Trade::price, (older, newer) -> newer, TreeMap::new));
        System.out.println("15 " + lastPx);
        // (d) toMap NPEs on null VALUES (HashMap.merge contract). groupingBy NPEs on null KEYS.

        // ------------------------------------------------------------ teeing (Java 12)
        // Two collectors in ONE pass, then combine. VWAP of AAPL buys = sum(p*q) / sum(q).
        BigDecimal vwap = TRADES.stream()
                .filter(t -> t.isin().equals("AAPL") && t.side() == Side.BUY)
                .collect(teeing(
                        reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add),
                        summingLong(Trade::qty),
                        (notional, qty) -> notional.divide(BigDecimal.valueOf(qty), 4, RoundingMode.HALF_EVEN)));
        System.out.println("16 VWAP AAPL " + vwap);
        // teeing for min AND max in one pass
        record Range(BigDecimal low, BigDecimal high) {}
        Range range = TRADES.stream().filter(t -> t.isin().equals("AAPL")).map(Trade::price)
                // Type witness <BigDecimal> needed: inference fails through teeing(minBy(naturalOrder()), ...).
                .collect(teeing(minBy(Comparator.<BigDecimal>naturalOrder()), maxBy(Comparator.<BigDecimal>naturalOrder()),
                        (mn, mx) -> new Range(mn.orElseThrow(), mx.orElseThrow())));
        System.out.println("17 " + range);

        // ------------------------------------------------------------ summarizing
        LongSummaryStatistics qtyStats = TRADES.stream().collect(summarizingLong(Trade::qty));
        System.out.println("18 n=" + qtyStats.getCount() + " sum=" + qtyStats.getSum() + " min=" + qtyStats.getMin()
                + " max=" + qtyStats.getMax() + " avg=" + qtyStats.getAverage());

        // ------------------------------------------------------------ joining
        String csv = TRADES.stream().map(Trade::tradeId).collect(joining(",", "[", "]"));
        System.out.println("19 " + csv);

        // ------------------------------------------------------------ collectingAndThen
        // Post-process the final result: wrap as unmodifiable, take size, unwrap Optional...
        List<String> sortedIsins = TRADES.stream().map(Trade::isin).distinct().sorted()
                .collect(collectingAndThen(toList(), List::copyOf));
        int distinctAccounts = TRADES.stream().map(Trade::accountId).collect(collectingAndThen(toSet(), Set::size));
        System.out.println("20 " + sortedIsins + " " + distinctAccounts);

        // ------------------------------------------------------------ grouping then streaming the map
        // "Top account by traded notional" - a very common interview shape.
        Optional<Map.Entry<String, BigDecimal>> topAccount = TRADES.stream()
                .collect(groupingBy(Trade::accountId, reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add)))
                .entrySet().stream()
                .max(Map.Entry.comparingByValue());
        System.out.println("21 " + topAccount.orElseThrow());

        // Sorting a map by value DESC and keeping order: LinkedHashMap supplier in toMap.
        Map<String, Long> volumeRank = TRADES.stream()
                .collect(groupingBy(Trade::isin, summingLong(Trade::qty)))
                .entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, java.util.LinkedHashMap::new));
        System.out.println("22 " + volumeRank);

        // Average cost per position (BUYs only), BigDecimal-safe, in one pipeline with teeing as downstream.
        Map<PositionKey, BigDecimal> avgCost = TRADES.stream()
                .filter(t -> t.side() == Side.BUY)
                .collect(groupingBy(t -> new PositionKey(t.accountId(), t.isin()),
                        () -> new TreeMap<>(Comparator.comparing(PositionKey::accountId).thenComparing(PositionKey::isin)),
                        teeing(reducing(BigDecimal.ZERO, Trade::notional, BigDecimal::add), summingLong(Trade::qty),
                                (n, q) -> n.divide(BigDecimal.valueOf(q), 2, RoundingMode.HALF_EVEN))));
        avgCost.forEach((k, v) -> System.out.println("23 " + k.accountId() + " " + k.isin() + " avg " + v));
    }
}

/* Expected output:
1 {AAPL=[T1, T3, T4], MSFT=[T2, T6], SAP=[T5, T7]}
2 {ACC-1=3, ACC-2=2, ACC-3=2}
3 6
4 {EUR=7210.00, USD=8866.50}
5 {ACC-1={AAPL=6, MSFT=5}, ACC-2={AAPL=20, MSFT=-1}, ACC-3={SAP=60}}
6 {ACC-1=[AAPL, MSFT], ACC-2=[AAPL, MSFT], ACC-3=[SAP]}
7 {AAPL=T3, MSFT=T2, SAP=T5}
8 {ACC-1=1, ACC-2=1, ACC-3=0}
9 {AAPL=11.333333333333334, MSFT=3.0, SAP=30.0}
10 {BUY=95, SELL=5}
11 {false=[T1, T4, T6, T7], true=[T2, T3, T5]}
12 {false=7, true=0}
13 SAP
14 Duplicate key AAPL
15 {AAPL=188.00, MSFT=416.00, SAP=121.00}
16 VWAP AAPL 187.4333
17 Range[low=187.40, high=188.00]
18 n=7 sum=100 min=1 max=50 avg=14.285714285714286
19 [T1,T2,T3,T4,T5,T6,T7]
20 [AAPL, MSFT, SAP] 3
21 ACC-3=7210.00
22 {SAP=60, AAPL=34, MSFT=6}
23 ACC-1 AAPL avg 187.50
23 ACC-1 MSFT avg 415.10
23 ACC-2 AAPL avg 187.40
23 ACC-3 SAP avg 120.17
*/
