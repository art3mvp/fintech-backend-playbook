package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/** Amount + ISO 4217 currency. Never a double: binary floating point cannot represent 0.10 exactly. */
public record Money(BigDecimal amount, Currency currency) {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        // Reject more decimals than the currency allows (EUR/USD: 2). Some instruments are quoted with more
        // precision than the currency's minor unit; if you need that, model "Price" separately from "Money".
        // stripTrailingZeros so "185.200" is accepted for EUR (it is still 185.20).
        if (amount.stripTrailingZeros().scale() > currency.getDefaultFractionDigits()) {
            throw new IllegalArgumentException("too many decimals for " + currency.getCurrencyCode() + ": " + amount);
        }
    }

    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }
}
