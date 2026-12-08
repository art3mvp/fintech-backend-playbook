package com.acme.invest.order.patterns.decorator;

import com.acme.invest.order.application.port.out.ReferencePricePort;
import com.acme.invest.order.domain.model.Isin;
import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.domain.model.Side;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DECORATOR on a port: same interface, wraps the real adapter, adds a short-lived cache.
 * The use case does not change; the composition root decides whether to wrap:
 *   new CachingReferencePriceAdapter(new PricingReferencePriceAdapter(client), Duration.ofMillis(500), clock)
 *
 * TTL must be tiny for prices: a stale quote turns into a wrong buying-power reservation.
 * Spring's @Cacheable/@Transactional/@Retryable are the same pattern generated as AOP proxies.
 */
public final class CachingReferencePriceAdapter implements ReferencePricePort {

    private record Entry(Money price, Instant expiresAt) {
    }

    private record Key(Isin isin, Side side) {
    }

    private final ReferencePricePort delegate;
    private final Duration ttl;
    private final Clock clock;
    private final Map<Key, Entry> cache = new ConcurrentHashMap<>();

    public CachingReferencePriceAdapter(ReferencePricePort delegate, Duration ttl, Clock clock) {
        this.delegate = delegate;
        this.ttl = ttl;
        this.clock = clock;
    }

    @Override
    public Money referencePrice(Isin isin, Side side) {
        var now = clock.instant();
        // compute() is atomic per key: concurrent callers for the same ISIN trigger one remote call.
        return cache.compute(new Key(isin, side), (k, cached) ->
                cached != null && cached.expiresAt().isAfter(now)
                        ? cached
                        : new Entry(delegate.referencePrice(isin, side), now.plus(ttl))
        ).price();
    }
}
