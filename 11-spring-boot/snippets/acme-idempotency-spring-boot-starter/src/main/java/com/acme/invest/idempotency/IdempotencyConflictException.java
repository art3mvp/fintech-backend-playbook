package com.acme.invest.idempotency;

/** Same key still in flight, or same key reused with a different payload. Map to HTTP 409. */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(String message) {
        super(message);
    }
}
