package com.acme.invest.order.domain.exception;

/**
 * Base class for business-rule violations. The web adapter maps these to 422 problem+json;
 * the domain itself knows nothing about HTTP status codes.
 */
public abstract class OrderDomainException extends RuntimeException {

    protected OrderDomainException(String message) {
        super(message);
    }

    /** Stable, machine-readable code for API clients (and for metrics/alerting). */
    public abstract String code();
}
