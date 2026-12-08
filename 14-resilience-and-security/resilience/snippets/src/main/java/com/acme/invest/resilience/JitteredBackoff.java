package com.acme.invest.resilience;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Exponential backoff with jitter, without any library.
 *
 * Why jitter: plain exponential backoff still synchronises clients. If 5,000 app instances all fail at
 * t=0 they all retry at t=100ms, t=200ms, t=400ms... and hit the recovering dependency in waves.
 * Randomising the delay spreads those retries over the whole window.
 *
 * Two strategies are offered:
 *  - FULL:         delay = random(0, min(cap, base * 2^attempt))
 *                  Best spread, lowest total load on the dependency. Default choice.
 *  - DECORRELATED: delay = min(cap, random(base, previousDelay * 3))
 *                  Grows from the previous actual delay rather than the attempt number; also spreads well
 *                  and never drops to ~0, which some teams prefer for user-facing calls.
 *
 * Instances are immutable and thread-safe; DECORRELATED needs the previous delay, so the caller passes it.
 */
public record JitteredBackoff(Duration base, Duration cap, Strategy strategy) {

    public enum Strategy { FULL, DECORRELATED }

    public JitteredBackoff {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(cap, "cap");
        Objects.requireNonNull(strategy, "strategy");
        if (base.isNegative() || base.isZero()) throw new IllegalArgumentException("base must be > 0");
        if (cap.compareTo(base) < 0) throw new IllegalArgumentException("cap must be >= base");
    }

    /**
     * @param attempt       0 for the first retry, 1 for the second, ...
     * @param previousDelay the delay actually used before the previous retry (ignored by FULL)
     */
    public Duration nextDelay(int attempt, Duration previousDelay) {
        if (attempt < 0) throw new IllegalArgumentException("attempt must be >= 0");
        long baseMs = base.toMillis();
        long capMs = cap.toMillis();
        var random = ThreadLocalRandom.current();

        return switch (strategy) {
            case FULL -> {
                // Clamp the shift so 2^attempt cannot overflow a long for large attempt numbers.
                long exp = baseMs << Math.min(attempt, 30);
                long ceiling = Math.min(capMs, exp <= 0 ? capMs : exp);
                yield Duration.ofMillis(random.nextLong(ceiling + 1)); // inclusive upper bound
            }
            case DECORRELATED -> {
                long prev = previousDelay == null ? baseMs : Math.max(baseMs, previousDelay.toMillis());
                long upper = Math.max(baseMs + 1, Math.min(capMs, prev * 3));
                yield Duration.ofMillis(Math.min(capMs, random.nextLong(baseMs, upper + 1)));
            }
        };
    }
}
