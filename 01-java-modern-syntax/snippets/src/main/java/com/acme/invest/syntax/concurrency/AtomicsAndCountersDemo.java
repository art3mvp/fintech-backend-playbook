package com.acme.invest.syntax.concurrency;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Counters and per-key aggregation under concurrency: what is atomic and what is not.
 * Scenario: execution-service consumers on several threads count fills and volume per ISIN.
 */
public class AtomicsAndCountersDemo {

    static final int THREADS = 8;
    static final int PER_THREAD = 50_000;
    static final List<String> ISINS = List.of("US0378331005", "US5949181045", "DE0007164600");

    static int unsafeCounter = 0;            // count++ = read, add, write: three steps, NOT atomic
    static volatile int volatileCounter = 0; // volatile = visibility only, still NOT atomic for ++
    static int syncCounter = 0;

    static synchronized void syncIncrement() { syncCounter++; }

    static void runConcurrently(Runnable perIteration) {
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            for (int t = 0; t < THREADS; t++) {
                pool.submit(() -> { for (int i = 0; i < PER_THREAD; i++) perIteration.run(); });
            }
        }
    }

    public static void main(String[] args) {
        int expected = THREADS * PER_THREAD;

        runConcurrently(() -> unsafeCounter++);
        runConcurrently(() -> volatileCounter++);
        runConcurrently(AtomicsAndCountersDemo::syncIncrement);
        // Lost updates are likely but not guaranteed on every run, so print the invariant, not the number.
        System.out.println("unsafe   <= expected: " + (unsafeCounter <= expected));
        System.out.println("volatile <= expected: " + (volatileCounter <= expected));
        System.out.println("synchronized: " + syncCounter);

        // AtomicLong: CAS-based, one memory location. Good for IDs/sequence numbers (you need the value back).
        AtomicLong fillSequence = new AtomicLong();
        runConcurrently(fillSequence::incrementAndGet);
        System.out.println("AtomicLong: " + fillSequence.get());
        // Other atomic ops: getAndAdd, addAndGet, updateAndGet(x -> ...), accumulateAndGet(v, Math::max), compareAndSet

        AtomicLong highWaterMark = new AtomicLong();
        List.of(5L, 42L, 17L).forEach(q -> highWaterMark.accumulateAndGet(q, Math::max)); // atomic max
        System.out.println("max fill qty: " + highWaterMark.get());

        // LongAdder: striped cells, threads rarely contend. Much better than AtomicLong for HOT counters
        // written by many threads and read rarely (metrics). sum() is not an atomic snapshot.
        LongAdder fillsProcessed = new LongAdder();
        runConcurrently(fillsProcessed::increment);
        System.out.println("LongAdder: " + fillsProcessed.sum());

        // ConcurrentHashMap: individual ops are thread-safe; COMPOUND ops must use the atomic methods.
        Map<String, Long> volumeByIsin = new ConcurrentHashMap<>();
        runConcurrently(() -> {
            String isin = ISINS.get((int) (Thread.currentThread().threadId() % ISINS.size()));
            volumeByIsin.merge(isin, 1L, Long::sum); // atomic read-modify-write per key
        });
        System.out.println("CHM merge total: " + volumeByIsin.values().stream().mapToLong(Long::longValue).sum());

        // Best of both: ConcurrentHashMap<String, LongAdder> for hot per-key counters.
        ConcurrentHashMap<String, LongAdder> fillsByIsin = new ConcurrentHashMap<>();
        runConcurrently(() -> fillsByIsin.computeIfAbsent("US0378331005", k -> new LongAdder()).increment());
        System.out.println("CHM<LongAdder>: " + fillsByIsin.get("US0378331005").sum());

        // BROKEN compound op (don't): two thread-safe calls != one atomic operation.
        //   if (!map.containsKey(k)) map.put(k, v);   -> use putIfAbsent / computeIfAbsent
        //   map.put(k, map.get(k) + 1);               -> use merge / compute
        // ConcurrentHashMap rejects null keys and null values (NPE), unlike HashMap.

        // ReadWriteLock: many concurrent readers, exclusive writer. Fits a rarely-updated reference table
        // (e.g. trading calendar). For a single reference swap, a volatile immutable Map is simpler.
        PriceTable table = new PriceTable();
        table.update("US0378331005", 190L);
        System.out.println("read-write lock read: " + table.get("US0378331005"));
    }

    static final class PriceTable {
        private final ReentrantReadWriteLock rw = new ReentrantReadWriteLock();
        private final Map<String, Long> pricesInCents = new TreeMap<>();

        Long get(String isin) {
            rw.readLock().lock();
            try { return pricesInCents.get(isin); } finally { rw.readLock().unlock(); }
        }

        void update(String isin, long cents) {
            rw.writeLock().lock();
            try { pricesInCents.put(isin, cents); } finally { rw.writeLock().unlock(); }
        }
    }
}

/* Expected output:
unsafe   <= expected: true
volatile <= expected: true
synchronized: 400000
AtomicLong: 400000
max fill qty: 42
LongAdder: 400000
CHM merge total: 400000
CHM<LongAdder>: 400000
read-write lock read: 190
*/
