package com.acme.invest.order.pricing;

public class PricingUnavailableException extends RuntimeException {

    public PricingUnavailableException(String isin, Throwable cause) {
        super("No usable quote for " + isin, cause);
    }
}
