import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * 18 - Per-account rate limiter: at most N order requests in any rolling window of W ms.
 * Pattern: design - sliding log (deque of timestamps) per key; token bucket as the O(1)-memory alternative.
 */
public class Solution {

    /** Exact rolling window. Memory: O(N) timestamps per active account. */
    static final class SlidingLogRateLimiter {
        private final int maxRequests;
        private final long windowMs;
        private final ConcurrentHashMap<String, ArrayDeque<Long>> logs = new ConcurrentHashMap<>();

        SlidingLogRateLimiter(int maxRequests, long windowMs) {
            this.maxRequests = maxRequests;
            this.windowMs = windowMs;
        }

        /** A request at now counts the accepted requests with timestamp in (now - window, now]. */
        boolean tryAcquire(String accountId, long nowMs) {
            ArrayDeque<Long> log = logs.computeIfAbsent(accountId, id -> new ArrayDeque<>());
            synchronized (log) {   // lock per account: different accounts never contend
                while (!log.isEmpty() && log.peekFirst() <= nowMs - windowMs) log.pollFirst();
                if (log.size() >= maxRequests) return false;   // denied requests are not recorded
                log.addLast(nowMs);
                return true;
            }
        }
    }

    /** Token bucket with integer math: tokens kept in milli-tokens so refill needs no floating point. */
    static final class TokenBucket {
        private final long capacityMilli;
        private final long refillPerSecond;
        private long tokensMilli;
        private long lastRefillMs;

        TokenBucket(long capacity, long refillPerSecond, long nowMs) {
            this.capacityMilli = capacity * 1000;
            this.refillPerSecond = refillPerSecond;
            this.tokensMilli = capacityMilli;   // starts full: allows an initial burst
            this.lastRefillMs = nowMs;
        }

        synchronized boolean tryAcquire(long nowMs) {
            long elapsed = Math.max(0, nowMs - lastRefillMs);
            // refillPerSecond tokens per 1000 ms == refillPerSecond milli-tokens per ms
            tokensMilli = Math.min(capacityMilli, tokensMilli + elapsed * refillPerSecond);
            lastRefillMs = nowMs;
            if (tokensMilli < 1000) return false;
            tokensMilli -= 1000;
            return true;
        }
    }

    record Call(String accountId, long tsMs) {}

    public static void main(String[] args) throws Exception {
        var limiter = new SlidingLogRateLimiter(3, 1000);
        var calls = List.of(new Call("A", 0), new Call("A", 100), new Call("A", 200), new Call("A", 300),
                new Call("B", 300), new Call("A", 1000), new Call("A", 1050), new Call("A", 1100));
        System.out.println("sliding log (3 per 1000 ms): " + calls.stream()
                .map(c -> String.valueOf(limiter.tryAcquire(c.accountId(), c.tsMs())))
                .collect(Collectors.joining(" ")));

        var bucket = new TokenBucket(2, 1, 0);
        System.out.println("token bucket (cap 2, 1/s):   " + IntStream.of(0, 0, 0, 500, 1000, 3000, 3000)
                .mapToObj(t -> String.valueOf(bucket.tryAcquire(t)))
                .collect(Collectors.joining(" ")));

        // Concurrency smoke test: 1000 virtual threads, same account, same instant, limit 100
        var concurrentLimiter = new SlidingLogRateLimiter(100, 1000);
        var allowed = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {   // close() waits for all tasks
            for (int i = 0; i < 1000; i++) {
                executor.submit(() -> {
                    if (concurrentLimiter.tryAcquire("HOT", 5_000)) allowed.incrementAndGet();
                });
            }
        }
        System.out.println("concurrent allowed=" + allowed.get());
    }
}
