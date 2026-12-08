package com.acme.invest.order.domain;

import java.util.UUID;

/**
 * Domain exceptions. They carry business meaning only; the mapping to HTTP status codes happens in
 * {@code ApiExceptionHandler}, so the domain never imports anything from Spring Web.
 */
public final class OrderExceptions {

    private OrderExceptions() {
    }

    /** -> 404. Also thrown when the order exists but belongs to another customer (do not leak existence). */
    public static final class OrderNotFoundException extends RuntimeException {
        public OrderNotFoundException(UUID orderId) {
            super("Order " + orderId + " not found");
        }
    }

    /** -> 412. The client's If-Match version is stale: someone (often the execution flow) changed the order. */
    public static final class VersionMismatchException extends RuntimeException {
        private final long currentVersion;

        public VersionMismatchException(UUID orderId, long expected, long current) {
            super("Order " + orderId + " is at version " + current + ", request expected " + expected);
            this.currentVersion = current;
        }

        public long currentVersion() {
            return currentVersion;
        }
    }

    /** -> 409. The request is valid but conflicts with the current state (e.g. cancel a FILLED order). */
    public static final class OrderStateConflictException extends RuntimeException {
        public OrderStateConflictException(String message) {
            super(message);
        }
    }

    /** -> 422. Syntactically fine, semantically refused by a business rule (buying power, market closed...). */
    public static final class BusinessRuleViolationException extends RuntimeException {
        private final String code;

        public BusinessRuleViolationException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
