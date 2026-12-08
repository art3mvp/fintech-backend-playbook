package com.acme.invest.common.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * Corrected version of AI example #1 (see verification.md): money is an exact decimal plus an
 * ISO 4217 currency. Never double/float: 0.1 + 0.2 != 0.3 in binary floating point, and errors
 * accumulate across thousands of fills.
 */
public record Money(BigDecimal amount, Currency currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money of(String amount, String currencyCode) {
        // String constructor: new BigDecimal(0.1) would capture the binary approximation of 0.1
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    /** Exact multiplication (e.g. price x quantity). Rounding is a separate, explicit step. */
    public Money times(BigDecimal factor) {
        return new Money(amount.multiply(factor), currency);
    }

    /** Rounds to the currency's minor units (EUR 2, JPY 0, ...). HALF_EVEN avoids systematic bias. */
    public Money roundedToMinorUnits() {
        int scale = Math.max(currency.getDefaultFractionDigits(), 0);
        return new Money(amount.setScale(scale, RoundingMode.HALF_EVEN), currency);
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public Money max(Money other) {
        return compareTo(other) >= 0 ? this : other;
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        // compareTo, not equals: BigDecimal.equals treats 1.0 and 1.00 as different
        return amount.compareTo(other.amount);
    }

    /** Value equality ignoring scale, so 10.0 EUR equals 10.00 EUR. */
    public boolean isSameValueAs(Money other) {
        return currency.equals(other.currency) && amount.compareTo(other.amount) == 0;
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException(
                    "Currency mismatch: " + currency + " vs " + other.currency + " (convert explicitly via pricing-service FX)");
        }
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency.getCurrencyCode();
    }
}
