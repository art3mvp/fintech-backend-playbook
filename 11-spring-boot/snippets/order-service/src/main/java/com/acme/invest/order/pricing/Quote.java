package com.acme.invest.order.pricing;

import com.acme.invest.order.domain.Money;

import java.time.Duration;
import java.time.Instant;

public record Quote(String isin, Money bid, Money ask, Instant asOf) {

    public boolean isOlderThan(Duration maxAge, Instant now) {
        return asOf.plus(maxAge).isBefore(now);
    }
}
