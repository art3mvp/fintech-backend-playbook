package com.acme.invest.order.domain.model;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * ISIN (ISO 6166): 2-letter country, 9 alphanumeric chars, 1 check digit.
 * Validating in the value object means an invalid ISIN can never exist inside the domain,
 * so no service has to re-check it ("make illegal states unrepresentable").
 */
public record Isin(String value) {

    private static final Pattern FORMAT = Pattern.compile("[A-Z]{2}[A-Z0-9]{9}[0-9]");

    public Isin {
        Objects.requireNonNull(value, "value");
        if (!FORMAT.matcher(value).matches() || !hasValidCheckDigit(value)) {
            throw new IllegalArgumentException("Invalid ISIN: " + value);
        }
    }

    /** Letters become two digits (A=10 .. Z=35), then Luhn over the resulting digit string. */
    private static boolean hasValidCheckDigit(String isin) {
        var digits = new StringBuilder();
        isin.chars().forEach(c -> digits.append(Character.getNumericValue(c)));
        int sum = 0;
        boolean doubleIt = false;
        // A loop is clearer than a stream here: Luhn depends on position from the right.
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }

    @Override
    public String toString() {
        return value;
    }
}
