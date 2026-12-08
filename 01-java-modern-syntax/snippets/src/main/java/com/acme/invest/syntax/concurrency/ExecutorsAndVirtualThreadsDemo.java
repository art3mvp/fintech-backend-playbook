package com.acme.invest.syntax.concurrency;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/**
 * ExecutorService basics (platform thread pools) and virtual threads (final in Java 21, JEP 444).
 *
 * Mental model:
 *  - Platform thread = OS thread: ~1 MB stack reserved, expensive to create, you POOL them (a few hundred max).
 *  - Virtual thread  = JVM-scheduled, mounted on a small pool of carrier threads; when it blocks on I/O
 *    (socket, sleep, lock) it unmounts and the carrier runs another one. Cheap: create one per task, never pool.
 *  - Virtual threads improve THROUGHPUT of blocking I/O work, not the speed of CPU-bound work.
 */
public class ExecutorsAndVirtualThreadsDemo {

    record SettlementResult(String tradeId, boolean ok) {}

    static SettlementResult settle(String tradeId) {
        try {
            Thread.sleep(50); // simulated blocking call to a custodian API
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new SettlementResult(tradeId, false);
        }
        return new SettlementResult(tradeId, true);
    }

    public static void main(String[] args) throws Exception {
        // ------------------------------------------------------------ 1. Fixed pool: submit, Future, invokeAll
        ExecutorService pool = Executors.newFixedThreadPool(4); // bounded concurrency for CPU work / limited resources
        try {
            Future<SettlementResult> f = pool.submit(() -> settle("T1")); // Callable -> Future
            System.out.println("1 " + f.get(1, TimeUnit.SECONDS));       // always bound waits in prod code

            List<Callable<SettlementResult>> batch = List.of(() -> settle("T2"), () -> settle("T3"));
            List<Future<SettlementResult>> results = pool.invokeAll(batch); // waits for all
            for (Future<SettlementResult> r : results) System.out.println("1 " + r.get());

            Future<Integer> failing = pool.submit(() -> { throw new IllegalStateException("custodian down"); });
            try {
                failing.get();
            } catch (ExecutionException e) { // the task's exception is wrapped; it does not kill the pool
                System.out.println("1 failed: " + e.getCause().getMessage());
            }
        } finally {
            // Classic shutdown idiom: stop accepting, wait, then force.
            pool.shutdown();
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) pool.shutdownNow();
        }

        // ------------------------------------------------------------ 2. Virtual threads: one per task
        // 10,000 blocking tasks of 50 ms. With a 4-thread pool that is ~125 s; with virtual threads well under 5 s.
        AtomicInteger ok = new AtomicInteger();
        long start = System.nanoTime();
        try (ExecutorService vts = Executors.newVirtualThreadPerTaskExecutor()) { // AutoCloseable (Java 19+)
            IntStream.range(0, 10_000).forEach(i -> vts.submit(() -> {
                if (settle("T" + i).ok()) ok.incrementAndGet();
            }));
        } // close() waits for all submitted tasks
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        System.out.println("2 settled " + ok.get() + ", under 5s: " + (took.toSeconds() < 5));

        // ------------------------------------------------------------ 3. Creating virtual threads directly
        Thread vt = Thread.ofVirtual().name("settlement-", 0).start(() ->
                System.out.println("3 running in " + Thread.currentThread().getName()
                        + ", virtual=" + Thread.currentThread().isVirtual()));
        vt.join();
        Thread vt2 = Thread.startVirtualThread(() -> { /* fire-and-forget style */ });
        vt2.join();
        System.out.println("3 virtual threads are daemon: " + vt.isDaemon());

        // ------------------------------------------------------------ 4. Rules for virtual threads (Java 21)
        // - Don't pool them. Limit access to a scarce resource with a Semaphore instead of a small pool.
        // - Java 21-23: blocking inside "synchronized" PINS the carrier thread (fixed in JDK 24 by JEP 491).
        //   On 21, prefer ReentrantLock around blocking I/O in hot paths.
        // - ThreadLocal works but millions of threads x heavy ThreadLocals = memory. Avoid caching expensive
        //   objects in ThreadLocals (e.g. per-thread formatters); ScopedValue is still preview in 21.
        // - CPU-bound work gains nothing: use a fixed pool sized ~ #cores or parallel streams.
        java.util.concurrent.Semaphore custodianLimit = new java.util.concurrent.Semaphore(20); // max 20 in flight
        try (var vts = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = IntStream.range(0, 100).mapToObj(i -> vts.submit(() -> {
                custodianLimit.acquire();
                try {
                    return settle("T" + i);
                } finally {
                    custodianLimit.release();
                }
            })).toList();
            long okCount = futures.stream().map(fut -> {
                try { return fut.get(); } catch (Exception e) { throw new IllegalStateException(e); }
            }).filter(SettlementResult::ok).count();
            System.out.println("4 with semaphore: " + okCount);
        }
    }
}

/* Expected output:
1 SettlementResult[tradeId=T1, ok=true]
1 SettlementResult[tradeId=T2, ok=true]
1 SettlementResult[tradeId=T3, ok=true]
1 failed: custodian down
2 settled 10000, under 5s: true
3 running in settlement-0, virtual=true
3 virtual threads are daemon: true
4 with semaphore: 100
*/
