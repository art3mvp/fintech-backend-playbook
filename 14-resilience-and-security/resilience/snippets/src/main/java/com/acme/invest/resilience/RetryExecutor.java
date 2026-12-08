package com.acme.invest.resilience;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Predicate;

/**
 * A small retry loop built on {@link JitteredBackoff}. In a Spring service you would normally use
 * Resilience4j (see PricingClient); this class exists so you can explain every line by hand.
 *
 * Three guards that a naive retry loop forgets:
 *  1. Only retry what is retryable (timeouts, 503, connection reset) and NEVER a 4xx business rejection.
 *  2. Respect an overall deadline: the caller's own timeout. Retrying after the caller gave up is pure waste.
 *  3. Only retry operations that are idempotent (natively, or because we send an idempotency key).
 *
 * A plain loop is used instead of streams on purpose: control flow with sleeps, exceptions and early
 * exits is clearer as a loop.
 */
public final class RetryExecutor {

    private final JitteredBackoff backoff;
    private final int maxAttempts;                 // total attempts, including the first call
    private final Predicate<Throwable> retryable;

    public RetryExecutor(JitteredBackoff backoff, int maxAttempts, Predicate<Throwable> retryable) {
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be >= 1");
        this.backoff = Objects.requireNonNull(backoff);
        this.maxAttempts = maxAttempts;
        this.retryable = Objects.requireNonNull(retryable);
    }

    public <T> T call(Callable<T> action, Instant deadline) throws Exception {
        Duration previousDelay = null;
        for (int attempt = 0; ; attempt++) {
            try {
                return action.call();
            } catch (Exception e) {
                boolean lastAttempt = attempt + 1 >= maxAttempts;
                if (lastAttempt || !retryable.test(e)) {
                    throw e;
                }
                Duration delay = backoff.nextDelay(attempt, previousDelay);
                // Do not sleep past the caller's deadline: fail now so the caller can fall back.
                if (Instant.now().plus(delay).isAfter(deadline)) {
                    throw e;
                }
                previousDelay = delay;
                Thread.sleep(delay); // fine on virtual threads; on platform threads this holds a thread
            }
        }
    }
}
