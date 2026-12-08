package com.acme.invest.order.pricing;

import com.acme.invest.common.Money;

import java.time.Duration;
import java.time.Instant;

/**
 * A quote as seen by order-service. {@code stale} is set when the value came from the fallback cache, so
 * every consumer (UI, pre-trade checks) can decide what a stale value is allowed to be used for.
 */
public record Quote(String isin, Money bid, Money ask, Instant asOf, boolean stale) {

    public Quote asStale() {
        return new Quote(isin, bid, ask, asOf, true);
    }

    public Duration age(Instant now) {
        return Duration.between(asOf, now);
    }
}
