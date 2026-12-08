package com.acme.invest.order.patterns.strategy;

import com.acme.invest.order.domain.model.Money;

import java.math.BigDecimal;

/**
 * fee = max(notional x rate, minimum). Rates come from configuration, never hard-coded.
 * minimum must be in the instrument currency (Money refuses cross-currency comparison); a real
 * plan holds one minimum per currency.
 */
public record PercentageWithMinimumFeePolicy(BigDecimal rate, Money minimum) implements FeePolicy {

    @Override
    public Money feeFor(OrderDraft draft, Money notional) {
        var proportional = notional.multiply(rate);
        return proportional.isLessThan(minimum) ? minimum : proportional;
    }
}
