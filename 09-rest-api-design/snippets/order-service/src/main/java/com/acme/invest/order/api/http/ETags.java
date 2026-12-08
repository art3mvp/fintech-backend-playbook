package com.acme.invest.order.api.http;

import java.util.OptionalLong;

/**
 * Maps the order's optimistic-locking version to a strong ETag and back.
 * <p>
 * Why a version and not a hash of the body: the version is already in the row (no extra work), it changes on
 * every state transition, and it is exactly what the conditional UPDATE needs ("... WHERE version = ?").
 * Why strong (no W/ prefix): If-Match uses the strong comparison function (RFC 9110 section 13.1.1), so a weak
 * validator can never satisfy it.
 */
public final class ETags {

    private ETags() {
    }

    public static String of(long version) {
        return "\"" + version + "\"";
    }

    /**
     * Parses an If-Match header into the expected version.
     *
     * @return empty if the header is "*" (meaning "any current representation", i.e. no version check)
     * @throws MalformedETagException if the header is a weak tag, a list, or not one of our tags
     */
    public static OptionalLong parseIfMatch(String ifMatch) {
        var value = ifMatch.strip();
        if (value.equals("*")) {
            return OptionalLong.empty();
        }
        // RFC 9110 allows a comma-separated list. One order has exactly one current version, so a list
        // can never be a meaningful precondition for our use case: refuse it rather than guess.
        if (value.contains(",")) {
            throw new MalformedETagException("If-Match must contain exactly one entity tag");
        }
        if (value.startsWith("W/")) {
            throw new MalformedETagException("Weak entity tags cannot be used with If-Match");
        }
        if (value.length() < 3 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
            throw new MalformedETagException("Entity tag must be a quoted string, e.g. \"7\"");
        }
        var inner = value.substring(1, value.length() - 1);
        try {
            return OptionalLong.of(Long.parseLong(inner));
        } catch (NumberFormatException e) {
            // Not an ETag we ever issued: treat as a failed precondition-in-the-making, but report it as bad input.
            throw new MalformedETagException("Unknown entity tag " + value);
        }
    }

    public static final class MalformedETagException extends RuntimeException {
        public MalformedETagException(String message) {
            super(message);
        }
    }
}
