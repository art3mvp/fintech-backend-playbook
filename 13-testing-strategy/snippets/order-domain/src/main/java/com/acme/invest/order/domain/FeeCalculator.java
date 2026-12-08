package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Map;

/** Pure function from (notional, schedule) to commission: the ideal target for parameterized tests. */
public final class FeeCalculator {

    private static final BigDecimal BPS_DIVISOR = new BigDecimal("10000");
    private final Map<Currency, FeeSchedule> schedules;

    public FeeCalculator(Map<Currency, FeeSchedule> schedules) {
        this.schedules = Map.copyOf(schedules);
    }

    public Money commission(Money notional) {
        if (notional.isNegative()) {
            throw new IllegalArgumentException("Notional cannot be negative: " + notional);
        }
        var schedule = schedules.get(notional.currency());
        if (schedule == null) {
            throw new IllegalArgumentException("No fee schedule for " + notional.currency());
        }
        // HALF_EVEN (banker's rounding) avoids a systematic upward bias across millions of trades
        var proportional = notional.times(schedule.rateBps().divide(BPS_DIVISOR), RoundingMode.HALF_EVEN);
        return proportional.max(schedule.minimum());
    }
}
