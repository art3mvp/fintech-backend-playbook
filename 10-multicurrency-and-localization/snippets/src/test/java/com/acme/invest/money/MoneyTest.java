package com.acme.invest.money;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoneyTest {

    static final Currency EUR = Currency.getInstance("EUR");
    static final Currency JPY = Currency.getInstance("JPY");

    // ---------- BigDecimal traps that Money exists to hide ----------

    @Test
    void bigDecimalEqualsIsScaleSensitiveButCompareToIsNot() {
        assertNotEquals(new BigDecimal("2.0"), new BigDecimal("2.00"));
        assertEquals(0, new BigDecimal("2.0").compareTo(new BigDecimal("2.00")));
        // TreeSet uses compareTo, HashSet uses equals: same two values, different set sizes
        assertEquals(1, new TreeSet<>(Set.of(new BigDecimal("1.0"), new BigDecimal("1.00"))).size());
        assertEquals(2, Set.of(new BigDecimal("1.0"), new BigDecimal("1.00")).size());
    }

    @Test
    void doubleCannotRepresentCents() {
        assertNotEquals(0.3, 0.1 + 0.2);
        assertEquals("0.1000000000000000055511151231257827021181583404541015625", new BigDecimal(0.1).toPlainString());
        assertEquals("0.1", BigDecimal.valueOf(0.1).toPlainString()); // valueOf goes via Double.toString
    }

    @Test
    void stripTrailingZerosCanProduceScientificNotation() {
        BigDecimal hundred = new BigDecimal("100").stripTrailingZeros();
        assertEquals("1E+2", hundred.toString());
        assertEquals("100", hundred.toPlainString());
        assertEquals(-2, hundred.scale());
    }

    @Test
    void divisionWithoutRoundingModeThrowsForNonTerminatingResults() {
        assertThrows(ArithmeticException.class, () -> BigDecimal.ONE.divide(new BigDecimal("3")));
    }

    // ---------- Money invariants ----------

    @Test
    void scaleIsNormalisedSoEqualsMeansNumericEquality() {
        assertEquals(Money.of("10.5", "EUR"), Money.of("10.500", "EUR"));
        assertEquals(Money.of("10.5", "EUR").hashCode(), Money.of("10.50", "EUR").hashCode());
        assertEquals("EUR 10.50", Money.of("10.5", "EUR").toString());
        assertEquals("JPY 1500", Money.of("1500.0", "JPY").toString());
        assertEquals("KWD 1.250", Money.of("1.25", "KWD").toString());
    }

    @Test
    void refusesToRoundSilently() {
        assertThrows(IllegalArgumentException.class, () -> Money.of("10.005", "EUR"));
        assertThrows(IllegalArgumentException.class, () -> Money.of("100.5", "JPY"));
        assertEquals("EUR 10.00", Money.of(new BigDecimal("10.005"), EUR, RoundingMode.HALF_EVEN).toString());
        assertEquals("EUR 10.01", Money.of(new BigDecimal("10.005"), EUR, RoundingMode.HALF_UP).toString());
    }

    @Test
    void rejectsNonCashIsoCodes() {
        assertThrows(IllegalArgumentException.class, () -> Money.of("1", "XAU")); // gold: no minor unit
    }

    @ParameterizedTest(name = "{0} minor units of {1} = {2}")
    @CsvSource({
            "1050, EUR, 10.50",
            "1050, JPY, 1050",
            "1050, KWD, 1.050",
            "-1,   USD, -0.01",
            "7,    CLF, 0.0007"
    })
    void minorUnitsDependOnTheCurrency(long minor, String code, String expected) {
        Money m = Money.ofMinor(minor, Currency.getInstance(code));
        assertEquals(new BigDecimal(expected), m.amount());
        assertEquals(minor, m.toMinorUnits());
    }

    @Test
    void arithmeticAcrossCurrenciesIsRejected() {
        assertThrows(Money.CurrencyMismatchException.class, () -> Money.of("1", "EUR").plus(Money.of("1", "USD")));
        assertThrows(Money.CurrencyMismatchException.class, () -> Money.of("1", "EUR").compareTo(Money.of("1", "USD")));
    }

    @Test
    void multiplicationByADecimalNeedsAnExplicitRoundingMode() {
        Money fee = Money.of("1234.56", "EUR").times(new BigDecimal("0.0025"), RoundingMode.HALF_EVEN);
        assertEquals(Money.of("3.09", "EUR"), fee); // 3.0864 -> 3.09
        assertEquals(Money.of("30.00", "EUR"), Money.of("7.50", "EUR").times(4));
    }

    @ParameterizedTest(name = "{0} with {1} -> {2}")
    @CsvSource({
            "2.345, HALF_EVEN, 2.34",
            "2.355, HALF_EVEN, 2.36",
            "2.345, HALF_UP,   2.35",
            "-2.345, HALF_UP,  -2.35",
            "2.349, DOWN,      2.34",
            "-2.341, FLOOR,    -2.35"
    })
    void roundingModesAreBusinessRules(String raw, RoundingMode mode, String expected) {
        assertEquals(Money.of(expected, "EUR"), Money.of(new BigDecimal(raw), EUR, mode));
    }

    // ---------- allocation ----------

    @Test
    void allocatesWithoutLosingACent() {
        assertEquals(List.of(Money.of("33.34", "EUR"), Money.of("33.33", "EUR"), Money.of("33.33", "EUR")),
                Money.of("100.00", "EUR").allocate(1, 1, 1));
        assertEquals(List.of(Money.of("0.02", "EUR"), Money.of("0.02", "EUR"), Money.of("0.01", "EUR")),
                Money.of("0.05", "EUR").allocate(1, 1, 1));
    }

    @Test
    void negativeAmountsAllocateAsAMirrorImage() {
        assertEquals(List.of(Money.of("-33.34", "EUR"), Money.of("-33.33", "EUR"), Money.of("-33.33", "EUR")),
                Money.of("-100.00", "EUR").allocate(1, 1, 1));
    }

    @Test
    void largestRemainderWinsNotTheFirstSlot() {
        // 10 cents by 1:2:4 -> exact shares 1.43, 2.86, 5.71; floors 1+2+5 = 8, two cents left over.
        // Remainders .43/.86/.71 -> the extra cents go to slots 2 and 3 (a naive "first slots" approach gives 2,3,5).
        assertEquals(List.of(Money.of("0.01", "EUR"), Money.of("0.03", "EUR"), Money.of("0.06", "EUR")),
                Money.of("0.10", "EUR").allocate(1, 2, 4));
        // Decimal weights (target portfolio weights) work the same way
        assertEquals(List.of(Money.of("60.00", "EUR"), Money.of("30.00", "EUR"), Money.of("10.00", "EUR")),
                Money.of("100.00", "EUR").allocate(List.of(new BigDecimal("0.6"), new BigDecimal("0.3"), new BigDecimal("0.1"))));
    }

    @Test
    void allocationRespectsZeroDecimalCurrencies() {
        assertEquals(List.of(Money.of("334", "JPY"), Money.of("333", "JPY"), Money.of("333", "JPY")),
                Money.of("1000", "JPY").allocate(1, 1, 1));
    }

    @ParameterizedTest
    @CsvSource({"0.01, EUR", "999.99, EUR", "12345, JPY", "7.777, KWD", "-0.07, EUR"})
    void allocationAlwaysSumsToTheOriginal(String amount, String code) {
        Money total = Money.of(amount, code);
        for (int n = 1; n <= 7; n++) {
            int[] ratios = new int[n];
            for (int i = 0; i < n; i++) ratios[i] = i + 1; // uneven ratios 1:2:3:...
            Money sum = total.allocate(ratios).stream().reduce(Money.zero(total.currency()), Money::plus);
            assertEquals(total, sum);
        }
    }

    @Test
    void comparisonHelpers() {
        assertTrue(Money.of("10", "EUR").isGreaterThan(Money.of("9.99", "EUR")));
        assertFalse(Money.of("0.00", "EUR").isNegative());
        assertTrue(Money.zero(JPY).isZero());
    }
}
