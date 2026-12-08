package com.acme.invest.order.pricing;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Last-known-good quote per ISIN, used only by the fallback path. In-memory per instance is enough here:
 * the cache only needs to bridge short outages, and prices.v1 on Kafka refreshes it continuously
 * (a listener can call put(...) as well). Bounded by the instrument universe, so no eviction needed.
 */
@Component
public class QuoteCache {

    private final ConcurrentMap<String, Quote> lastKnown = new ConcurrentHashMap<>();

    public void put(Quote quote) {
        // Keep the newest value only: an out-of-order response must not overwrite a fresher one.
        lastKnown.merge(quote.isin(), quote, (old, neu) -> neu.asOf().isAfter(old.asOf()) ? neu : old);
    }

    public Optional<Quote> get(String isin) {
        return Optional.ofNullable(lastKnown.get(isin));
    }
}
