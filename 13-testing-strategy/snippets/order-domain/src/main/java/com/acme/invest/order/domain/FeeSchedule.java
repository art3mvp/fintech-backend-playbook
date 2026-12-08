package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.util.Objects;

/** Commission = max(minimum, notional x rateBps / 10 000). One schedule per currency/market. */
public record FeeSchedule(BigDecimal rateBps, Money minimum) {
    public FeeSchedule {
        Objects.requireNonNull(rateBps, "rateBps");
        Objects.requireNonNull(minimum, "minimum");
        if (rateBps.signum() < 0 || minimum.isNegative()) {
            throw new IllegalArgumentException("Fee schedule cannot be negative");
        }
    }
}
