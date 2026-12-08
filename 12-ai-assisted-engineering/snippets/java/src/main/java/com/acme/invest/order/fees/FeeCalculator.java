package com.acme.invest.order.fees;

import com.acme.invest.common.money.Money;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;

/**
 * Corrected version of AI example #1 (see verification.md).
 * Fee = max(rate x notional, minimum fee for the currency), rounded to minor units once, at the end.
 */
public final class FeeCalculator {

    private final BigDecimal rate;                      // e.g. 0.0010 = 0.10%
    private final Map<Currency, Money> minimumFees;     // configured per currency, not hard-coded EUR

    public FeeCalculator(BigDecimal rate, Map<Currency, Money> minimumFees) {
        if (rate.signum() < 0) {
            throw new IllegalArgumentException("rate must be >= 0");
        }
        this.rate = rate;
        this.minimumFees = Map.copyOf(minimumFees);
    }

    public Money feeFor(BigDecimal quantity, Money price) {
        if (quantity.signum() <= 0) {
            throw new IllegalArgumentException("quantity must be > 0");
        }
        Money minimum = minimumFees.get(price.currency());
        if (minimum == null) {
            // Fail loudly: silently charging zero fee is a revenue and conduct problem
            throw new IllegalArgumentException("No minimum fee configured for " + price.currency());
        }
        Money notional = price.times(quantity);          // exact
        Money proportional = notional.times(rate);       // exact
        return proportional.max(minimum).roundedToMinorUnits(); // round once, at the boundary
    }
}
