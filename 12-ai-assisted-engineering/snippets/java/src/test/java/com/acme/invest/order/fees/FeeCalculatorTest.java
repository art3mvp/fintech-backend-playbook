package com.acme.invest.order.fees;

import com.acme.invest.common.money.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests written from the SPEC (0.10% of notional, minimum 1.00 per currency, HALF_EVEN to minor
 * units), not from the implementation. Compare with the "asserts nothing" test in verification.md.
 */
class FeeCalculatorTest {

    private static final Currency EUR = Currency.getInstance("EUR");
    private static final Currency JPY = Currency.getInstance("JPY");

    private final FeeCalculator calculator = new FeeCalculator(
            new BigDecimal("0.0010"),
            Map.of(EUR, Money.of("1.00", "EUR"), JPY, Money.of("150", "JPY")));

    @ParameterizedTest(name = "{0} x {1} EUR -> fee {2} EUR")
    @CsvSource({
            "10,    50.00,   1.00",   // notional 500 -> 0.50, minimum applies
            "10,    100.00,  1.00",   // notional 1000 -> exactly 1.00, boundary
            "10,    100.10,  1.00",   // 1.001 -> HALF_EVEN -> 1.00
            "15,    100.10,  1.50",   // 1.5015 -> 1.50
            "3,     333.35,  1.00",   // 1.00005 -> 1.00
            "1000,  12.345,  12.34",  // 12.345 -> HALF_EVEN keeps the even digit: 12.34
            "1000,  12.355,  12.36"   // 12.355 -> 12.36
    })
    void feeInEuroFollowsSpec(String quantity, String price, String expectedFee) {
        Money fee = calculator.feeFor(new BigDecimal(quantity), Money.of(price, "EUR"));

        assertThat(fee.currency()).isEqualTo(EUR);
        assertThat(fee.amount()).isEqualByComparingTo(expectedFee);
        assertThat(fee.amount().scale()).isEqualTo(2); // always in minor units
    }

    @Test
    void yenHasNoDecimals() {
        Money fee = calculator.feeFor(new BigDecimal("100"), Money.of("2501", "JPY")); // 250.1 JPY

        assertThat(fee.amount()).isEqualByComparingTo("250");
        assertThat(fee.amount().scale()).isZero();
    }

    @Test
    void largeOrdersKeepFullPrecision() {
        // Large notional: exact arithmetic, result printed without exponent (double would print 1.2345678901E8)
        Money fee = calculator.feeFor(new BigDecimal("1000"), Money.of("123456789.01", "EUR"));

        assertThat(fee.amount()).isEqualByComparingTo("123456789.01");
    }

    @Test
    void unknownCurrencyIsRejectedNotChargedZero() {
        assertThatThrownBy(() -> calculator.feeFor(BigDecimal.ONE, Money.of("10.00", "USD")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("USD");
    }

    @Test
    void nonPositiveQuantityIsRejected() {
        assertThatThrownBy(() -> calculator.feeFor(BigDecimal.ZERO, Money.of("10.00", "EUR")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
