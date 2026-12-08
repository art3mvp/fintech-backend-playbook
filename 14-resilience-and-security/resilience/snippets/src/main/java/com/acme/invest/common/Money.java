package com.acme.invest.common;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * Minimal copy of the shared-kernel Money type so the snippets in this directory are self-contained.
 * Amounts are always BigDecimal + ISO 4217 currency; never double.
 */
public record Money(BigDecimal amount, Currency currency) {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money of(String amount, String isoCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(isoCode));
    }
}
