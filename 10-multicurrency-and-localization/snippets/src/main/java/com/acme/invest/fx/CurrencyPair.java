package com.acme.invest.fx;

import java.util.Currency;
import java.util.Objects;

/**
 * BASE/QUOTE. A rate of 1.0850 for EUR/USD means "1 EUR (base) costs 1.0850 USD (quote)".
 * Market convention decides which side is base (EUR/USD, GBP/USD, USD/JPY, EUR/GBP), so never
 * assume "USD is always the quote": store the pair explicitly.
 */
public record CurrencyPair(Currency base, Currency quote) {

    public CurrencyPair {
        Objects.requireNonNull(base);
        Objects.requireNonNull(quote);
        if (base.equals(quote)) throw new IllegalArgumentException("Degenerate pair " + base);
    }

    /** Parses "EUR/USD" or "EURUSD". */
    public static CurrencyPair parse(String s) {
        String compact = s.replace("/", "");
        if (compact.length() != 6) throw new IllegalArgumentException("Bad pair: " + s);
        return new CurrencyPair(Currency.getInstance(compact.substring(0, 3)), Currency.getInstance(compact.substring(3)));
    }

    public CurrencyPair inverse() {
        return new CurrencyPair(quote, base);
    }

    @Override
    public String toString() {
        return base.getCurrencyCode() + "/" + quote.getCurrencyCode();
    }
}
