package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/** Money is always BigDecimal + ISO 4217 currency. Never double. */
public record Money(BigDecimal amount, Currency currency) {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money of(String amount, String isoCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(isoCode));
    }

    public Money times(BigDecimal factor) {
        return new Money(amount.multiply(factor), currency);
    }

    public boolean isGreaterThan(Money other) {
        requireSameCurrency(other);
        return amount.compareTo(other.amount) > 0; // compareTo, not equals: 1.0 and 1.00 are equal amounts
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Currency mismatch: " + currency + " vs " + other.currency);
        }
    }
}
