package com.acme.invest.syntax.streams;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * Laziness, reuse, side effects, toMap duplicates/nulls, boxing, parallel streams.
 * Every block prints something deterministic; the comments say what goes wrong in real code.
 */
public class StreamPitfallsDemo {

    record Trade(String tradeId, String isin, long qty, BigDecimal price) {}

    static final List<Trade> TRADES = List.of(
            new Trade("T1", "AAPL", 10, new BigDecimal("187.50")),
            new Trade("T2", "MSFT", 5, new BigDecimal("415.10")),
            new Trade("T3", "AAPL", 20, new BigDecimal("187.40")));

    public static void main(String[] args) {
        // 1. LAZINESS: intermediate ops do nothing until a terminal op runs.
        AtomicInteger evaluated = new AtomicInteger();
        Stream<Trade> pipeline = TRADES.stream().filter(t -> { evaluated.incrementAndGet(); return t.qty() > 5; });
        System.out.println("1 before terminal: " + evaluated.get());
        pipeline.findFirst();                    // short-circuits after the first match
        System.out.println("1 after findFirst: " + evaluated.get());

        // Elements flow ONE BY ONE through the whole pipeline (vertical), not stage by stage.
        List<String> trace = new ArrayList<>();
        Stream.of("T1", "T2").peek(s -> trace.add("peek " + s)).map(s -> { trace.add("map " + s); return s; }).toList();
        System.out.println("1 order: " + trace);

        // 2. A stream can be consumed ONCE.
        Stream<Trade> s = TRADES.stream();
        s.count();
        try {
            s.count();
        } catch (IllegalStateException e) {
            System.out.println("2 " + e.getMessage());
        }
        // Fix: keep a Supplier<Stream<T>> or (better) the source collection, and call .stream() again.

        // 3. peek() may NOT run: since Java 9, count() can skip the pipeline when the size is known.
        AtomicInteger peeked = new AtomicInteger();
        long n = TRADES.stream().peek(t -> peeked.incrementAndGet()).count();
        System.out.println("3 count=" + n + " peeked=" + peeked.get()); // peeked=0 ! Never put logic in peek.

        // 4. SIDE EFFECTS into an external collection: works sequentially, breaks in parallel.
        List<Long> unsafe = new ArrayList<>();
        LongStream.range(0, 1_000).forEach(unsafe::add);              // sequential: OK but not idiomatic
        List<Long> safe = LongStream.range(0, 100_000).parallel().boxed().toList(); // collector handles merging
        System.out.println("4 sizes " + unsafe.size() + " " + safe.size());
        // With .parallel() + unsafe::add on ArrayList you get lost elements, nulls or ArrayIndexOutOfBounds.
        // Rule: build results with collect/toList/reduce, never by mutating outside state from a lambda.

        // 5. toMap with duplicate keys -> IllegalStateException; with a null value -> NPE.
        try {
            TRADES.stream().collect(Collectors.toMap(Trade::isin, Trade::qty));
        } catch (IllegalStateException e) {
            System.out.println("5 duplicate key -> IllegalStateException");
        }
        try {
            Stream.of("AAPL").collect(Collectors.toMap(k -> k, k -> (String) null));
        } catch (NullPointerException e) {
            System.out.println("5 null value -> NullPointerException");
        }
        Map<String, Long> qtyByIsin = TRADES.stream().collect(Collectors.toMap(Trade::isin, Trade::qty, Long::sum));
        System.out.println("5 fixed: " + new java.util.TreeMap<>(qtyByIsin));

        // 6. MODIFYING THE SOURCE while streaming: undefined behaviour. ConcurrentModificationException is only
        //    best-effort (ArrayList's spliterator checks at the END), so here the shifted array yields a null first.
        List<String> ids = new ArrayList<>(List.of("O1", "O2", "O3"));
        try {
            ids.stream().forEach(id -> { if (id.equals("O2")) ids.remove(id); });
        } catch (ConcurrentModificationException | NullPointerException e) {
            System.out.println("6 broken: " + e.getClass().getSimpleName());
        }
        ids.removeIf(id -> id.equals("O2"));   // correct in-place removal
        System.out.println("6 " + ids);

        // 7. BOXING: Stream<Long>.reduce(0L, Long::sum) allocates boxes; mapToLong(...).sum() does not.
        long boxed = TRADES.stream().map(Trade::qty).reduce(0L, Long::sum);
        long primitive = TRADES.stream().mapToLong(Trade::qty).sum();
        System.out.println("7 " + boxed + " == " + primitive);
        // Also: Stream<Integer>.sorted() then compare with == beyond the Integer cache (-128..127) is a bug.

        // 8. reduce IDENTITY must be a true identity (x op identity == x). Wrong identity breaks in parallel.
        int seq = IntStream.rangeClosed(1, 4).reduce(10, Integer::sum);             // 10 + 1+2+3+4 = 20
        int par = IntStream.rangeClosed(1, 4).parallel().reduce(10, Integer::sum);  // identity added per chunk
        System.out.println("8 sequential=" + seq + " parallelDiffers=" + (par != seq));

        // 9. Non-associative operation in parallel (subtraction): sequential and parallel disagree.
        int seqSub = IntStream.rangeClosed(1, 100).reduce(0, (a, b) -> a - b);
        int parSub = IntStream.rangeClosed(1, 100).parallel().reduce(0, (a, b) -> a - b);
        System.out.println("9 sequential=" + seqSub + " parallelDiffers=" + (parSub != seqSub));

        // 10. forEach on a parallel stream is unordered; forEachOrdered restores encounter order (and kills parallelism).
        List<Integer> ordered = Collections.synchronizedList(new ArrayList<>());
        IntStream.range(0, 5).parallel().forEachOrdered(ordered::add);
        System.out.println("10 " + ordered);

        // 11. Checked exceptions don't fit java.util.function interfaces: wrap them, don't swallow them.
        List<BigDecimal> parsed = Stream.of("1.5", "2.25").map(StreamPitfallsDemo::parsePrice).toList();
        System.out.println("11 " + parsed);

        // 12. Infinite streams need a short-circuit op BEFORE stateful ops: iterate(...).sorted().limit(5) never ends.
        System.out.println("12 " + Stream.iterate(1, i -> i * 2).limit(5).sorted().toList());

        // 13. Optional.get() / orElseThrow() on findFirst of a possibly empty stream: decide the empty case explicitly.
        System.out.println("13 " + TRADES.stream().filter(t -> t.qty() > 1_000).findFirst().map(Trade::tradeId).orElse("none"));
    }

    /** Pretend this declares a checked exception (e.g. parsing from a file); convert to an unchecked one. */
    static BigDecimal parsePrice(String raw) {
        try {
            return parseChecked(raw);
        } catch (Exception e) {
            throw new IllegalArgumentException("bad price " + raw, e);
        }
    }

    static BigDecimal parseChecked(String raw) throws Exception {
        return new BigDecimal(raw);
    }
}

/* Expected output:
1 before terminal: 0
1 after findFirst: 1
1 order: [peek T1, map T1, peek T2, map T2]
2 stream has already been operated upon or closed
3 count=3 peeked=0
4 sizes 1000 100000
5 duplicate key -> IllegalStateException
5 null value -> NullPointerException
5 fixed: {AAPL=30, MSFT=5}
6 broken: NullPointerException
6 [O1, O3]
7 35 == 35
8 sequential=20 parallelDiffers=true
9 sequential=-5050 parallelDiffers=true
10 [0, 1, 2, 3, 4]
11 [1.5, 2.25]
12 [1, 2, 4, 8, 16]
13 none
*/
