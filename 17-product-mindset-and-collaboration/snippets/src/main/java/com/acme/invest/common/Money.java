package com.acme.invest.common;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/** Money is always BigDecimal + ISO 4217 currency, never double. */
public record Money(BigDecimal amount, Currency currency) {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }
}
