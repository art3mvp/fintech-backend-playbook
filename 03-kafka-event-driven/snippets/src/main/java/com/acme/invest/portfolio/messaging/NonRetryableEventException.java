package com.acme.invest.portfolio.messaging;

/**
 * The event is valid Kafka-wise but can never be processed as-is (e.g. a SELL fill larger than
 * the position). Retrying cannot help, so the error handler sends it straight to the DLT.
 */
public class NonRetryableEventException extends RuntimeException {

    public NonRetryableEventException(String message) {
        super(message);
    }
}
