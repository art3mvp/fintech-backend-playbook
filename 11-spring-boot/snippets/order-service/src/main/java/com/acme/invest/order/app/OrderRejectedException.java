package com.acme.invest.order.app;

/** Business rejection (HTTP 422). reasonCode is stable and machine-readable; message is for humans. */
public class OrderRejectedException extends RuntimeException {

    private final String reasonCode;

    public OrderRejectedException(String reasonCode, String message) {
        super(message);
        this.reasonCode = reasonCode;
    }

    public String reasonCode() {
        return reasonCode;
    }
}
