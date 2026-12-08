package com.acme.invest.order.application;

/** Port to pricing-service. */
public interface QuoteProvider {
    Quote latestQuote(String isin);
}
