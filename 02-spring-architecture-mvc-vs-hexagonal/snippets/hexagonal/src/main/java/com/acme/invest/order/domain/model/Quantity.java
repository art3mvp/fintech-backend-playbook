package com.acme.invest.order.domain.model;

import java.math.BigDecimal;
import java.util.Objects;

/** Number of units. BigDecimal because fractional shares exist in retail investing. */
public record Quantity(BigDecimal value) implements Comparable<Quantity> {

    public Quantity {
        Objects.requireNonNull(value, "value");
        if (value.signum() < 0) {
            throw new IllegalArgumentException("Quantity cannot be negative: " + value);
        }
        value = value.stripTrailingZeros(); // 10 and 10.000 must be equal
    }

    public static Quantity of(String value) {
        return new Quantity(new BigDecimal(value));
    }

    public boolean isPositive() {
        return value.signum() > 0;
    }

    public boolean isLessThan(Quantity other) {
        return compareTo(other) < 0;
    }

    @Override
    public int compareTo(Quantity other) {
        return value.compareTo(other.value);
    }
}
