package com.acme.invest.common.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * Amount + ISO 4217 currency. Never a double: binary floating point cannot represent 0.10 exactly,
 * and rounding errors on cash balances are a regulatory problem, not a cosmetic one.
 */
public record Money(BigDecimal amount, Currency currency) {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money times(BigDecimal factor) {
        // Keep extra precision for intermediate maths; round only when presenting or settling.
        return new Money(amount.multiply(factor), currency);
    }

    public Money roundedToMinorUnit() {
        return new Money(amount.setScale(currency.getDefaultFractionDigits(), RoundingMode.HALF_EVEN), currency);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            // FX conversion is an explicit business step (pricing-service rate + timestamp), never implicit.
            throw new IllegalArgumentException("Currency mismatch: " + currency + " vs " + other.currency);
        }
    }
}
