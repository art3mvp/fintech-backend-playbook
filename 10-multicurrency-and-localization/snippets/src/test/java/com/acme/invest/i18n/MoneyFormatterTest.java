package com.acme.invest.i18n;

import com.acme.invest.money.Money;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Locale x currency matrix. Expected values are the real JDK 21 (CLDR) outputs.
 * NBSP (U+00A0) and NNBSP (U+202F) are written as escapes: a test that "looks right" with a normal space
 * would fail, which is exactly the bug these tests catch (e.g. a snapshot test after a JDK upgrade).
 * These strings depend on the CLDR version shipped with the JDK: pin the JDK in CI and expect to update
 * them on major upgrades. Assert on structure (parse back, symbol present) if that churn is unacceptable.
 */
class MoneyFormatterTest {

    static Stream<Arguments> matrix() {
        return Stream.of(
                Arguments.of("en-US", "1234567.89", "EUR", "€1,234,567.89"),
                Arguments.of("de-DE", "1234567.89", "EUR", "1.234.567,89 €"),
                Arguments.of("fr-FR", "1234567.89", "EUR", "1 234 567,89 €"),
                Arguments.of("de-CH", "1234567.89", "EUR", "EUR 1’234’567.89"),
                Arguments.of("nl-NL", "1234567.89", "EUR", "€ 1.234.567,89"),
                Arguments.of("en-US", "1234567", "JPY", "¥1,234,567"),
                Arguments.of("en-GB", "1234567", "JPY", "JP¥1,234,567"),
                Arguments.of("ja-JP", "1234567", "JPY", "￥1,234,567"),       // full-width yen sign
                Arguments.of("es-ES", "1234567", "JPY", "1.234.567 JPY"),
                Arguments.of("en-US", "1234.567", "KWD", "KWD1,234.567"),     // three decimals kept
                Arguments.of("de-DE", "1234.567", "KWD", "1.234,567 KWD"),
                Arguments.of("en-US", "-1234.50", "USD", "-$1,234.50"),
                Arguments.of("en-GB", "-1234.50", "USD", "-US$1,234.50"),     // "$" is ambiguous outside the US
                Arguments.of("de-CH", "-1234.50", "USD", "$-1’234.50"),
                Arguments.of("hi-IN", "1234567.89", "EUR", "€1,234,567.89")   // JDK DecimalFormat: no lakh grouping
        );
    }

    @ParameterizedTest(name = "{0} {2} {1} -> {3}")
    @MethodSource("matrix")
    void formatsMoneyForTheUserLocale(String languageTag, String amount, String currency, String expected) {
        assertEquals(expected, MoneyFormatter.format(Money.of(amount, currency), Locale.forLanguageTag(languageTag)));
    }
}
