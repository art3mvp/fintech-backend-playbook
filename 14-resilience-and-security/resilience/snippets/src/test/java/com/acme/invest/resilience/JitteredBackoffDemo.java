package com.acme.invest.resilience;

import java.time.Duration;
import java.time.Instant;
import java.util.LongSummaryStatistics;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/**
 * Plain-JDK demo (no JUnit needed): javac + java to see the spread of delays and the retry loop.
 *   javac -d out $(find src -name '*.java' -path '*resilience*') && java -cp out com.acme.invest.resilience.JitteredBackoffDemo
 */
public final class JitteredBackoffDemo {

    public static void main(String[] args) throws Exception {
        var full = new JitteredBackoff(Duration.ofMillis(100), Duration.ofSeconds(5), JitteredBackoff.Strategy.FULL);

        // Spread of the 4th retry across 10,000 simulated clients: should be roughly uniform in [0, 1600] ms.
        LongSummaryStatistics stats = IntStream.range(0, 10_000)
                .mapToLong(i -> full.nextDelay(4, null).toMillis())
                .summaryStatistics();
        System.out.printf("FULL attempt=4 min=%d max=%d avg=%.0f%n", stats.getMin(), stats.getMax(), stats.getAverage());
        if (stats.getMax() > 1600) throw new AssertionError("delay exceeded base*2^4");

        // Cap is respected for huge attempt numbers (no overflow).
        long big = full.nextDelay(200, null).toMillis();
        if (big > 5000) throw new AssertionError("cap not respected: " + big);

        // Retry loop: fails twice with a retryable error, then succeeds.
        var calls = new AtomicInteger();
        var executor = new RetryExecutor(
                new JitteredBackoff(Duration.ofMillis(10), Duration.ofMillis(200), JitteredBackoff.Strategy.DECORRELATED),
                4,
                e -> e instanceof java.net.SocketTimeoutException);
        String result = executor.call(() -> {
            if (calls.incrementAndGet() < 3) throw new java.net.SocketTimeoutException("simulated");
            return "quote-ok";
        }, Instant.now().plusSeconds(2));
        System.out.println(result + " after " + calls.get() + " calls");

        // A non-retryable error is rethrown immediately.
        var businessCalls = new AtomicInteger();
        try {
            executor.call(() -> {
                businessCalls.incrementAndGet();
                throw new IllegalStateException("INSUFFICIENT_FUNDS");
            }, Instant.now().plusSeconds(2));
        } catch (IllegalStateException expected) {
            System.out.println("business error not retried, calls=" + businessCalls.get());
        }
    }
}
