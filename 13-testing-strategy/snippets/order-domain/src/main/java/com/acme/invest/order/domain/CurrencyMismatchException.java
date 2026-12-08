package com.acme.invest.order.domain;

import java.util.Currency;

public final class CurrencyMismatchException extends RuntimeException {
    public CurrencyMismatchException(Currency left, Currency right) {
        super("Cannot combine " + left + " with " + right + " without an explicit FX conversion");
    }
}
