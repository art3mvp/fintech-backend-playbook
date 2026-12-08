package com.acme.invest.i18n;

import java.util.Map;

/**
 * Thrown by domain code with a code and NAMED, typed arguments; it never contains user-facing text.
 * The web layer turns it into a localized ProblemDetail. The same arguments are exposed in the response
 * so a mobile client can build its own sentence in its own language.
 */
public class DomainException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ApiErrorCode code;
    private final transient Map<String, Object> args; // insertion-ordered (LinkedHashMap) by the caller

    public DomainException(ApiErrorCode code, Map<String, Object> args) {
        super(code.name() + " " + args); // log message: English-free, code + raw args
        this.code = code;
        this.args = args;
    }

    public ApiErrorCode code() {
        return code;
    }

    public Map<String, Object> args() {
        return args;
    }
}
