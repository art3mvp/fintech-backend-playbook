package com.acme.invest.order.domain;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ArgumentsProvider;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.support.ParameterDeclarations;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * A tour of the parameter sources on one pure function. In a real code base you would pick the
 * one or two that read best; they are all here so you can explain the differences.
 */
@DisplayName("FeeCalculator")
class FeeCalculatorTest {

    private static Map<Currency, FeeSchedule> schedules; // expensive or shared fixture: built once per class
    private FeeCalculator calculator;                     // fresh per test: JUnit creates a new instance per method

    @BeforeAll
    static void loadSchedules() {
        schedules = Map.of(
                Currency.getInstance("EUR"), new FeeSchedule(new BigDecimal("10"), Money.of("1.00", "EUR")),
                Currency.getInstance("USD"), new FeeSchedule(new BigDecimal("5"), Money.of("0.99", "USD")),
                Currency.getInstance("JPY"), new FeeSchedule(new BigDecimal("10"), Money.of("100", "JPY")));
    }

    @BeforeEach
    void newCalculator() {
        calculator = new FeeCalculator(schedules);
    }

    // 1. @CsvSource: the most readable table for small inputs -> expected output
    @ParameterizedTest(name = "[{index}] {0} {1} -> {2}")
    @CsvSource(textBlock = """
            # notional, currency, expected fee
              500.00,   EUR,      1.00      # below minimum -> minimum applies
              1000.00,  EUR,      1.00      # exactly at the break-even point
              12345.67, EUR,      12.35     # 12.345667 -> 12.35
              10025.00, EUR,      10.02     # 10.025 -> HALF_EVEN keeps the even digit
              10035.00, EUR,      10.04     # 10.035 -> HALF_EVEN rounds up to the even digit
              2000.00,  USD,      1.00
              1500000,  JPY,      1500      # zero-decimal currency
            """)
    void commission_from_inline_table(String notional, String currency, String expected) {
        assertThat(calculator.commission(Money.of(notional, currency)))
                .isEqualTo(Money.of(expected, currency));
    }

    // 2. @CsvFileSource: same idea, data kept in src/test/resources (good when finance/ops own the cases)
    @ParameterizedTest(name = "[{index}] {0} {1} -> {2}")
    @CsvFileSource(resources = "/fees/commission-cases.csv", numLinesToSkip = 1)
    void commission_from_csv_file(String notional, String currency, String expected) {
        assertThat(calculator.commission(Money.of(notional, currency)))
                .isEqualTo(Money.of(expected, currency));
    }

    // 3. @MethodSource: typed arguments (Money objects, not strings) built by a static factory
    @ParameterizedTest
    @MethodSource("minimumFeeCases")
    void small_orders_always_pay_the_minimum(Money notional, Money expectedMinimum) {
        assertThat(calculator.commission(notional)).isEqualTo(expectedMinimum);
    }

    static Stream<Arguments> minimumFeeCases() {
        return Stream.of(
                arguments(Money.of("0.00", "EUR"), Money.of("1.00", "EUR")),
                arguments(Money.of("0.01", "EUR"), Money.of("1.00", "EUR")),
                arguments(Money.of("999.99", "EUR"), Money.of("1.00", "EUR")),
                arguments(Money.of("1979.99", "USD"), Money.of("0.99", "USD")));
    }

    // 4. @ValueSource: one varying input, the expectation is a rule rather than a value
    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "-1000.00"})
    void negative_notional_is_a_programming_error(String notional) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> calculator.commission(Money.of(notional, "EUR")))
                .withMessageContaining("negative");
    }

    // 5. @ArgumentsSource: reusable provider class, shareable across test classes
    @ParameterizedTest
    @ArgumentsSource(UnsupportedCurrencies.class)
    void currencies_without_a_schedule_are_rejected(String currency) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> calculator.commission(Money.of("100", currency)))
                .withMessageContaining("No fee schedule");
    }

    static final class UnsupportedCurrencies implements ArgumentsProvider {
        // Two-argument signature since JUnit 5.13 (the ExtensionContext-only one is deprecated).
        // On JUnit <= 5.12 (Spring Boot 3.5's default) override provideArguments(ExtensionContext) instead.
        @Override
        public Stream<? extends Arguments> provideArguments(ParameterDeclarations parameters, ExtensionContext context) {
            return Stream.of("GBP", "CHF", "KWD").map(Arguments::of);
        }
    }

    // 6. @EnumSource is shown in OrderStateMachineTest.

    // 7. @Timeout: a guard against an accidental O(n^2) or a blocking call sneaking into a hot path.
    //    Keep the budget generous; tight timeouts are a classic source of flaky tests on shared CI runners.
    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void computing_a_day_of_fees_is_fast() {
        var total = IntStream.rangeClosed(1, 200_000)
                .mapToObj(i -> calculator.commission(Money.of(i + ".00", "EUR")))
                .reduce(Money.zero(Currency.getInstance("EUR")), Money::plus);

        assertThat(total.isPositive()).isTrue();
    }
}
