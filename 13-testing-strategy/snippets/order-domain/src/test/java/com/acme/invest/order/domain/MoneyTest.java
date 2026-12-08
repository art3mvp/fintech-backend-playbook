package com.acme.invest.order.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("Money")
class MoneyTest {

    @Nested
    @DisplayName("construction")
    class Construction {

        @Test
        void normalises_scale_to_the_currency_minor_unit() {
            var money = Money.of("10.5", "EUR");

            // assertAll reports every failed assertion, not only the first one
            assertAll(
                    () -> assertEquals(new BigDecimal("10.50"), money.amount()),
                    () -> assertEquals(2, money.amount().scale()),
                    () -> assertEquals("EUR", money.currency().getCurrencyCode()));
        }

        @Test
        void equal_amounts_with_different_input_scales_are_equal_values() {
            // Plain BigDecimal: new BigDecimal("10.0").equals(new BigDecimal("10.00")) is FALSE.
            assertThat(Money.of("10.0", "EUR")).isEqualTo(Money.of("10.00", "EUR"));
        }

        @ParameterizedTest(name = "{0} {1} is rejected (too many decimals)")
        @CsvSource({
                "10.001, EUR",  // EUR has 2 decimals
                "100.5,  JPY",  // JPY has 0 decimals
                "1.0001, BHD"   // BHD has 3 decimals
        })
        void refuses_silent_rounding(String amount, String currency) {
            assertThatThrownBy(() -> Money.of(amount, currency))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("decimals")
                    .hasCauseInstanceOf(ArithmeticException.class);
        }

        @ParameterizedTest
        @NullAndEmptySource                       // null and "" first...
        @ValueSource(strings = {" ", "EURO", "XXX"}) // ...then blank, unknown, and a code without minor unit
        void rejects_invalid_currency_codes(String code) {
            assertThatThrownBy(() -> Money.of("1.00", code))
                    .isInstanceOfAny(IllegalArgumentException.class, NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("arithmetic")
    class Arithmetic {

        @Test
        void adds_and_subtracts_in_the_same_currency() {
            var a = Money.of("100.10", "EUR");
            var b = Money.of("0.95", "EUR");

            assertThat(a.plus(b)).isEqualTo(Money.of("101.05", "EUR"));
            assertThat(a.minus(b)).isEqualTo(Money.of("99.15", "EUR"));
            assertThat(b.minus(a).isNegative()).isTrue();
        }

        @Test
        void refuses_to_mix_currencies() {
            assertThatThrownBy(() -> Money.of("1.00", "EUR").plus(Money.of("1.00", "USD")))
                    .isInstanceOf(CurrencyMismatchException.class)
                    .hasMessageContaining("EUR")
                    .hasMessageContaining("USD");
        }

        @ParameterizedTest(name = "{0} x {1} rounded {2} = {3}")
        @CsvSource({
                "10.00, 0.0015, HALF_EVEN, 0.02",   // 0.015 -> 0.02 (round half to even digit 2)
                "10.00, 0.0025, HALF_EVEN, 0.02",   // 0.025 -> 0.02 (banker's rounding keeps the even 2)
                "10.00, 0.0025, HALF_UP,   0.03",
                "33.33, 3,      UNNECESSARY, 99.99",
                "100.00, 0.33333, DOWN,    33.33",
                "100.00, 0.33333, UP,      33.34"
        })
        void multiplication_rounds_only_as_instructed(String amount, String factor, RoundingMode mode, String expected) {
            var result = Money.of(amount, "EUR").times(new BigDecimal(factor), mode);

            // AssertJ: compare BigDecimals by value, not by scale-sensitive equals
            assertThat(result.amount()).isEqualByComparingTo(expected);
        }
    }

    @Nested
    @DisplayName("allocation")
    class Allocation {

        @Test
        void splits_100_euros_three_ways_without_losing_a_cent() {
            var shares = Money.of("100.00", "EUR").allocate(List.of(1, 1, 1));

            assertThat(shares).extracting(Money::amount)
                    .usingElementComparator(BigDecimal::compareTo) // compare by value, ignore scale
                    .containsExactly(new BigDecimal("33.34"), new BigDecimal("33.33"), new BigDecimal("33.33"));
            assertThat(shares.stream().reduce(Money::plus)).contains(Money.of("100.00", "EUR"));
        }

        @Test
        void gives_nothing_to_a_zero_ratio() {
            var shares = Money.of("0.05", "EUR").allocate(List.of(0, 1, 1));

            assertThat(shares).containsExactly(
                    Money.of("0.00", "EUR"), Money.of("0.03", "EUR"), Money.of("0.02", "EUR"));
        }

        @Test
        void handles_negative_amounts_symmetrically() {
            // exact shares are -3.33.. and -6.66.. cents: the larger remainder gets the leftover cent
            var shares = Money.of("-0.10", "EUR").allocate(List.of(1, 2));

            assertThat(shares).containsExactly(Money.of("-0.03", "EUR"), Money.of("-0.07", "EUR"));
        }

        @Test
        void rejects_ratios_that_cannot_be_allocated() {
            var money = Money.of("1.00", "EUR");
            assertAll(
                    () -> assertThatThrownBy(() -> money.allocate(List.of())).isInstanceOf(IllegalArgumentException.class),
                    () -> assertThatThrownBy(() -> money.allocate(List.of(0, 0))).isInstanceOf(IllegalArgumentException.class),
                    () -> assertThatThrownBy(() -> money.allocate(List.of(1, -1))).isInstanceOf(IllegalArgumentException.class));
        }
    }
}
