package com.acme.invest.order.api.error;

import java.util.List;

/** Exceptions that only make sense at the HTTP boundary. */
public final class ApiExceptions {

    private ApiExceptions() {
    }

    /** -> 428 Precondition Required (RFC 6585): a state-changing call arrived without If-Match. */
    public static final class PreconditionRequiredException extends RuntimeException {
        public PreconditionRequiredException() {
            super("This operation requires an If-Match header with the order's current ETag");
        }
    }

    /** -> 403. The token is valid, but not for this account. */
    public static final class AccountAccessDeniedException extends RuntimeException {
        public AccountAccessDeniedException() {
            super("Not allowed to access this account");
        }
    }

    /** -> 400 or 422 for a JSON Merge Patch document we cannot apply. */
    public static final class InvalidPatchException extends RuntimeException {
        private final List<String> fieldErrors;
        private final boolean semantic;   // true -> 422 (well-formed but not applicable), false -> 400

        public InvalidPatchException(String message, List<String> fieldErrors, boolean semantic) {
            super(message);
            this.fieldErrors = List.copyOf(fieldErrors);
            this.semantic = semantic;
        }

        public List<String> fieldErrors() {
            return fieldErrors;
        }

        public boolean semantic() {
            return semantic;
        }
    }
}
