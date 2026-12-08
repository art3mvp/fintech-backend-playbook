package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * Money is always BigDecimal + ISO 4217 currency. Never double.
 * DynamoDB stores numbers as decimal strings with up to 38 significant digits,
 * so a BigDecimal round-trips without binary floating-point loss.
 */
public record Money(BigDecimal amount, Currency currency) {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money of(String amount, String isoCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(isoCode));
    }

    public Money multiply(BigDecimal factor) {
        return new Money(amount.multiply(factor), currency);
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    /** Plain string (no exponent) so DynamoDB receives "1250.50", not "1.2505E+3". */
    public String toDynamoNumber() {
        return amount.toPlainString();
    }
}
