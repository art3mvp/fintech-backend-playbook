package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

/**
 * Cash amount in an ISO 4217 currency.
 *
 * <p>Invariant: {@code amount.scale() == currency.getDefaultFractionDigits()}. The compact
 * constructor refuses any value that would need rounding to reach that scale, so rounding is
 * always an explicit decision of the caller (see {@link #times(BigDecimal, RoundingMode)}).
 * Because the scale is normalised, the record's generated {@code equals} is safe: 10.0 EUR and
 * 10.00 EUR become the same value (plain BigDecimal.equals would say they differ).
 */
public record Money(BigDecimal amount, Currency currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        int scale = currency.getDefaultFractionDigits();
        if (scale < 0) { // pseudo-currencies such as XXX have no minor unit
            throw new IllegalArgumentException("Unsupported currency " + currency);
        }
        try {
            amount = amount.setScale(scale, RoundingMode.UNNECESSARY); // throws if precision would be lost
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(
                    "%s has more than %d decimals for %s".formatted(amount, scale, currency), e);
        }
    }

    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    /** Multiplication can create extra decimals (price x fractional quantity, fee rates), so rounding is explicit. */
    public Money times(BigDecimal factor, RoundingMode rounding) {
        var raw = amount.multiply(factor);
        return new Money(raw.setScale(currency.getDefaultFractionDigits(), rounding), currency);
    }

    public Money max(Money other) {
        return compareTo(other) >= 0 ? this : other;
    }

    public boolean isNegative() { return amount.signum() < 0; }
    public boolean isZero()     { return amount.signum() == 0; }
    public boolean isPositive() { return amount.signum() > 0; }

    /**
     * Splits this amount by integer ratios without losing or inventing a single minor unit
     * (largest-remainder method). Each share is first truncated toward zero; the leftover minor
     * units are then handed out, one each, to the shares with the largest truncated remainder.
     * Result: every share is the floor or the ceiling of its exact value, a zero ratio gets zero,
     * and the shares always sum to the original amount.
     */
    public List<Money> allocate(List<Integer> ratios) {
        if (ratios.isEmpty() || ratios.stream().anyMatch(r -> r == null || r < 0)) {
            throw new IllegalArgumentException("Ratios must be non-empty and non-negative: " + ratios);
        }
        var total = BigInteger.valueOf(ratios.stream().mapToLong(Integer::longValue).sum());
        if (total.signum() == 0) {
            throw new IllegalArgumentException("At least one ratio must be positive");
        }
        BigInteger minorUnits = amount.unscaledValue(); // e.g. 100.01 EUR -> 10001
        var shares = new BigInteger[ratios.size()];
        var remainders = new BigInteger[ratios.size()];
        for (int i = 0; i < shares.length; i++) {
            // divideAndRemainder truncates toward zero, so negative amounts behave symmetrically
            var qr = minorUnits.multiply(BigInteger.valueOf(ratios.get(i))).divideAndRemainder(total);
            shares[i] = qr[0];
            remainders[i] = qr[1];
        }
        var allocated = Arrays.stream(shares).reduce(BigInteger.ZERO, BigInteger::add);
        int leftover = minorUnits.subtract(allocated).abs().intValueExact(); // always < ratios.size()
        var step = BigInteger.valueOf(minorUnits.signum());
        IntStream.range(0, shares.length).boxed()
                .sorted(Comparator.comparing((Integer i) -> remainders[i].abs()).reversed()) // stable: ties keep index order
                .limit(leftover)
                .forEach(i -> shares[i] = shares[i].add(step));

        int scale = currency.getDefaultFractionDigits();
        return Arrays.stream(shares).map(s -> new Money(new BigDecimal(s, scale), currency)).toList();
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return amount.compareTo(other.amount);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new CurrencyMismatchException(currency, other.currency);
        }
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency.getCurrencyCode();
    }
}
