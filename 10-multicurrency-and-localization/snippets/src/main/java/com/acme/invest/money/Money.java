package com.acme.invest.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

/**
 * An amount of money in one ISO 4217 currency, at the currency's minor-unit scale.
 *
 * <p>Design decisions (each one is an interview talking point):
 * <ul>
 *   <li>Immutable value object (record): safe to share across threads and to use as a map key.</li>
 *   <li>The compact constructor NORMALISES the scale to the currency's minor units
 *       (EUR 2, JPY 0, KWD 3). Because every instance of a currency has the same scale,
 *       the record's generated {@code equals}/{@code hashCode} (which delegate to
 *       {@link BigDecimal#equals}, a scale-sensitive method) behave like numeric equality.</li>
 *   <li>It REFUSES to round silently: {@code new Money(new BigDecimal("1.005"), EUR)} throws.
 *       Rounding is a business decision, so callers must use {@link #of(BigDecimal, Currency, RoundingMode)}
 *       and say which mode they want.</li>
 *   <li>Arithmetic across currencies throws. Converting is the job of the FX layer, never of Money.</li>
 * </ul>
 *
 * <p>This type is for settled cash amounts (balances, fees, trade consideration). Instrument prices
 * often need more decimals than the currency's minor unit (a share quoted at 12.3456 USD), so they are
 * modelled as a plain {@code BigDecimal} + currency (see {@code PortfolioValuation}) and only become
 * {@code Money} after multiplying by quantity and rounding once.
 */
public record Money(BigDecimal amount, Currency currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        int minorUnits = currency.getDefaultFractionDigits();
        if (minorUnits < 0) {
            // XAU, XDR, XXX...: ISO codes without a minor unit are not cash we can book.
            throw new IllegalArgumentException("Not a cash currency: " + currency.getCurrencyCode());
        }
        // stripTrailingZeros() so that "10.500" EUR is accepted (it is exactly 10.50) but "10.505" is not.
        // Note: stripTrailingZeros can make the scale NEGATIVE ("100" -> 1E+2, scale -2), which is fine here
        // because a negative scale is always <= minorUnits.
        if (amount.stripTrailingZeros().scale() > minorUnits) {
            throw new IllegalArgumentException("Amount " + amount.toPlainString() + " has more decimals than "
                    + currency.getCurrencyCode() + " allows (" + minorUnits + "); round explicitly");
        }
        amount = amount.setScale(minorUnits, RoundingMode.UNNECESSARY); // exact by construction
    }

    // ---------- factories ----------

    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public static Money of(BigDecimal amount, Currency currency) {
        return new Money(amount, currency);
    }

    /** The only factory that rounds: the caller must name the rounding mode (a documented business rule). */
    public static Money of(BigDecimal amount, Currency currency, RoundingMode rounding) {
        return new Money(amount.setScale(currency.getDefaultFractionDigits(), rounding), currency);
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    /** From minor units: 1050 EUR cents -> EUR 10.50, 1050 JPY -> JPY 1050, 1050 KWD fils -> KWD 1.050. */
    public static Money ofMinor(long minorUnits, Currency currency) {
        return new Money(BigDecimal.valueOf(minorUnits, currency.getDefaultFractionDigits()), currency);
    }

    /** Exact: throws ArithmeticException instead of overflowing a long. */
    public long toMinorUnits() {
        return amount.movePointRight(currency.getDefaultFractionDigits()).longValueExact();
    }

    // ---------- arithmetic (exact) ----------

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    public Money abs() {
        return new Money(amount.abs(), currency);
    }

    /** Multiplying by an integer never needs rounding. */
    public Money times(long factor) {
        return new Money(amount.multiply(BigDecimal.valueOf(factor)), currency);
    }

    /** Multiplying by a decimal (a rate, a fee percentage, a fractional quantity) may need rounding. */
    public Money times(BigDecimal factor, RoundingMode rounding) {
        return of(amount.multiply(factor), currency, rounding);
    }

    // ---------- allocation ----------

    /**
     * Splits this amount by integer ratios without creating or losing a single minor unit
     * (largest remainder method). Example: EUR 100.00 split 1:1:1 -> 33.34, 33.33, 33.33.
     */
    public List<Money> allocate(int... ratios) {
        return allocate(IntStream.of(ratios).mapToObj(BigDecimal::valueOf).toList());
    }

    /** Same as {@link #allocate(int...)} with decimal weights (e.g. portfolio target weights 0.6/0.3/0.1). */
    public List<Money> allocate(List<BigDecimal> weights) {
        if (weights.isEmpty()) throw new IllegalArgumentException("No weights");
        if (weights.stream().anyMatch(w -> w.signum() < 0)) throw new IllegalArgumentException("Negative weight");
        BigDecimal totalWeight = weights.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalWeight.signum() == 0) throw new IllegalArgumentException("Weights sum to zero");

        // Work in minor units on the absolute value; re-apply the sign at the end so that
        // -100.00 splits into -33.34, -33.33, -33.33 (mirror image of the positive case).
        BigDecimal totalMinor = BigDecimal.valueOf(Math.abs(toMinorUnits()));
        int n = weights.size();
        long[] shares = new long[n];
        BigDecimal[] remainders = new BigDecimal[n];
        long allocated = 0;
        for (int i = 0; i < n; i++) { // indexed loop: we fill two parallel arrays, a stream would be less clear
            BigDecimal exact = totalMinor.multiply(weights.get(i));
            BigDecimal[] qr = exact.divideAndRemainder(totalWeight); // integer part + exact remainder, no rounding
            shares[i] = qr[0].longValueExact();
            remainders[i] = qr[1];
            allocated += shares[i];
        }
        long leftover = totalMinor.longValueExact() - allocated; // always < n
        // Hand the leftover minor units to the largest remainders; ties go to the earlier index (deterministic).
        List<Integer> order = IntStream.range(0, n).boxed()
                .sorted(Comparator.comparing((Integer i) -> remainders[i]).reversed()
                        .thenComparing(Comparator.naturalOrder()))
                .toList();
        for (int k = 0; k < leftover; k++) {
            shares[order.get(k)]++;
        }
        int sign = amount.signum() < 0 ? -1 : 1;
        List<Money> result = new ArrayList<>(n);
        for (long share : shares) {
            result.add(ofMinor(sign * share, currency));
        }
        return List.copyOf(result);
    }

    // ---------- comparison ----------

    public boolean isZero() { return amount.signum() == 0; }
    public boolean isNegative() { return amount.signum() < 0; }
    public boolean isPositive() { return amount.signum() > 0; }

    public boolean isGreaterThan(Money other) { return compareTo(other) > 0; }
    public boolean isLessThan(Money other) { return compareTo(other) < 0; }

    /** Ordering only makes sense within one currency: EUR 10 vs USD 10 has no answer without an FX rate. */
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

    /** Machine format for logs and debugging, NOT for users (users get a locale-aware NumberFormat). */
    @Override
    public String toString() {
        return currency.getCurrencyCode() + " " + amount.toPlainString();
    }

    public static final class CurrencyMismatchException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        public CurrencyMismatchException(Currency a, Currency b) {
            super("Currency mismatch: " + a.getCurrencyCode() + " vs " + b.getCurrencyCode());
        }
    }
}
