package com.acme.invest.order.pricing;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * order-service -> pricing-service client, protected by retry + circuit breaker + bulkhead + time limiter.
 *
 * Why each layer:
 *  - TimeLimiter: an unbounded wait is the root of most cascading failures. 300 ms per attempt.
 *  - Bulkhead (thread pool): pricing slowness can only consume the pricing pool, never the Tomcat
 *    request threads that also serve "cancel order" and "get positions".
 *  - CircuitBreaker: when pricing is clearly down, stop sending it traffic so it can recover, and
 *    fail fast instead of making every user wait for the full timeout.
 *  - Retry: absorbs one-off blips (a pod restarting, a dropped connection). Safe because GET is idempotent.
 *  - Fallback: last known quote, explicitly flagged stale. We never invent a price.
 *
 * TimeLimiter and the THREADPOOL bulkhead require an async return type, hence CompletableFuture.
 * The blocking HTTP call runs on the bulkhead's own pool, so completedFuture(...) is the documented pattern.
 */
@Component
public class PricingClient {

    private static final Logger log = LoggerFactory.getLogger(PricingClient.class);
    /** Beyond this age a cached quote is useless even as an indication. */
    private static final Duration MAX_FALLBACK_AGE = Duration.ofMinutes(15);

    private final RestClient pricingRestClient; // built with connect/read timeouts, see PricingClientConfig
    private final QuoteCache quoteCache;
    private final Clock clock;

    public PricingClient(RestClient pricingRestClient, QuoteCache quoteCache, Clock clock) {
        this.pricingRestClient = pricingRestClient;
        this.quoteCache = quoteCache;
        this.clock = clock;
    }

    // The fallback sits on the OUTERMOST aspect (Retry). If it were on @CircuitBreaker, the breaker aspect would
    // turn every failure into a successful stale quote before Retry saw it, and nothing would ever be retried.
    @Retry(name = "pricing", fallbackMethod = "lastKnownQuote")
    @CircuitBreaker(name = "pricing")
    @TimeLimiter(name = "pricing")
    @Bulkhead(name = "pricing", type = Bulkhead.Type.THREADPOOL)
    public CompletableFuture<Quote> getQuote(String isin) {
        Quote quote = pricingRestClient.get()
                .uri("/v1/quotes/{isin}", isin)
                .retrieve()
                .body(Quote.class);
        quoteCache.put(quote); // keep the last good value for the fallback path
        return CompletableFuture.completedFuture(quote);
    }

    /**
     * Fallback: same parameters plus a Throwable, same return type. It runs once retries are exhausted, or
     * immediately for exceptions Retry ignores, including CallNotPermittedException when the breaker is OPEN.
     *
     * Degrade, but honestly: return the cached value marked stale, or fail. Callers that need a firm price
     * (e.g. the notional check for a MARKET order) must reject the order rather than use a stale value
     * outside its tolerance; the UI can display a stale quote with a "delayed" badge.
     */
    private CompletableFuture<Quote> lastKnownQuote(String isin, Throwable cause) {
        if (cause instanceof CallNotPermittedException) {
            log.debug("pricing breaker open, serving cache for {}", isin);
        } else {
            log.warn("pricing call failed for {}: {}", isin, cause.toString());
        }
        return quoteCache.get(isin)
                .filter(q -> q.age(clock.instant()).compareTo(MAX_FALLBACK_AGE) <= 0)
                .map(q -> CompletableFuture.completedFuture(q.asStale()))
                .orElseGet(() -> CompletableFuture.failedFuture(new PriceUnavailableException(isin, cause)));
    }

    public static final class PriceUnavailableException extends RuntimeException {
        public PriceUnavailableException(String isin, Throwable cause) {
            super("No usable price for " + isin, cause);
        }
    }
}
