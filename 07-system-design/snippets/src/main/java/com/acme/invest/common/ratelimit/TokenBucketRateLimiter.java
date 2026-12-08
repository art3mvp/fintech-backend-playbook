package com.acme.invest.common.ratelimit;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * In-process token bucket, one bucket per key (e.g. accountId for "max 10 orders/s per account").
 *
 * Semantics: the bucket holds at most {@code capacity} tokens (= allowed burst) and refills at
 * {@code refillPerSecond}. Each request takes one token; no token -> reject (HTTP 429 + Retry-After).
 *
 * Refill is lazy: we do not run a timer per bucket, we compute "tokens earned since last
 * call" on each access. That makes an idle bucket cost nothing but memory.
 *
 * Limits of this version (say them in the interview):
 *  - Per-instance: with N pods behind a load balancer the effective limit is up to N x the limit.
 *    For a global limit use the Redis version (snippets/redis/token_bucket.lua) or sticky routing by key.
 *  - The map grows with the number of keys: in production use a bounded cache with expiry (e.g. Caffeine).
 */
public final class TokenBucketRateLimiter {

    private final double capacity;
    private final double refillPerNano;
    private final LongSupplier nanoClock; // injectable so tests can move time deterministically
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(int capacity, double refillPerSecond, LongSupplier nanoClock) {
        if (capacity <= 0 || refillPerSecond <= 0) {
            throw new IllegalArgumentException("capacity and refill rate must be positive");
        }
        this.capacity = capacity;
        this.refillPerNano = refillPerSecond / Duration.ofSeconds(1).toNanos();
        this.nanoClock = nanoClock;
    }

    public TokenBucketRateLimiter(int capacity, double refillPerSecond) {
        this(capacity, refillPerSecond, System::nanoTime); // nanoTime: monotonic, unaffected by NTP jumps
    }

    /** @return a decision; when rejected it carries how long until one token is available. */
    public Decision tryAcquire(String key) {
        long now = nanoClock.getAsLong();
        // computeIfAbsent is atomic; the bucket starts full so a new client can burst immediately.
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(capacity, now));
        return bucket.tryTake(now);
    }

    public record Decision(boolean allowed, Duration retryAfter) {
        static Decision allow() {
            return new Decision(true, Duration.ZERO);
        }
    }

    private final class Bucket {
        private double tokens;          // double is fine here: tokens are not money
        private long lastRefillNanos;

        Bucket(double initialTokens, long now) {
            this.tokens = initialTokens;
            this.lastRefillNanos = now;
        }

        // A per-bucket lock is enough: contention is only between requests of the same key.
        synchronized Decision tryTake(long now) {
            long elapsed = Math.max(0, now - lastRefillNanos);
            tokens = Math.min(capacity, tokens + elapsed * refillPerNano);
            lastRefillNanos = now;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return Decision.allow();
            }
            long nanosUntilOneToken = (long) Math.ceil((1.0 - tokens) / refillPerNano);
            return new Decision(false, Duration.ofNanos(nanosUntilOneToken));
        }
    }
}
