package com.acme.invest.fx;

import com.acme.invest.fx.CurrencyConverter.Conversion;
import com.acme.invest.fx.CurrencyConverter.FxPolicy;
import com.acme.invest.money.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CurrencyConverterTest {

    static final Currency EUR = Currency.getInstance("EUR");
    static final Currency USD = Currency.getInstance("USD");
    static final Currency JPY = Currency.getInstance("JPY");
    static final Currency GBP = Currency.getInstance("GBP");

    static final Instant RATES_AT = Instant.parse("2026-03-09T14:00:00Z");
    static final FxSnapshot SNAPSHOT = FxSnapshot.of("fx-snap-8812", RATES_AT, USD,
            FxRate.of("EUR/USD", "1.0848", "1.0852", "LP-A", RATES_AT),
            FxRate.of("USD/JPY", "148.20", "148.24", "LP-A", RATES_AT));

    final CurrencyConverter converter =
            new CurrencyConverter(Clock.fixed(RATES_AT.plusSeconds(5), ZoneOffset.UTC));
    final FxPolicy policy = new FxPolicy(new BigDecimal("15"), RoundingMode.DOWN, Duration.ofSeconds(30));

    @Test
    void customerSellingBaseGetsBidMinusMarkupAndSeesTheFee() {
        Conversion c = converter.convertForCustomer(Money.of("1000.00", "EUR"), USD, SNAPSHOT, policy);

        assertEquals(0, new BigDecimal("1.0831728").compareTo(c.appliedRate())); // 1.0848 x (1 - 0.0015)
        assertEquals(Money.of("1083.17", "USD"), c.target());                      // 1083.1728 rounded DOWN
        assertEquals(Money.of("1.83", "USD"), c.feeInTarget());                     // vs 1085.00 at mid
        assertEquals("fx-snap-8812", c.snapshotId());                               // auditable
        assertEquals(RATES_AT, c.rateAsOf());
    }

    @Test
    void quoteToBaseUsesTheInverseWithSwappedSides() {
        Conversion c = converter.convertForCustomer(Money.of("1000.00", "USD"), EUR, SNAPSHOT, policy);

        assertTrue(c.derivedRate());
        // USD/EUR bid = 1 / (EUR/USD ask) = 1 / 1.0852
        assertEquals(new BigDecimal("0.9201068927386656"), c.appliedRate());
        assertEquals(Money.of("920.10", "EUR"), c.target());
    }

    @Test
    void inverseOfMidIsNotMidOfInverse() {
        FxRate eurUsd = FxRate.of("EUR/USD", "1.0848", "1.0852", "LP-A", RATES_AT);
        BigDecimal oneOverMid = BigDecimal.ONE.divide(eurUsd.mid(), FxRate.RATE_PRECISION);
        BigDecimal midOfInverse = eurUsd.inverse().mid();
        assertEquals(new BigDecimal("0.9216589861751152"), oneOverMid);
        assertEquals(new BigDecimal("0.9216590174914402"), midOfInverse);
        assertNotEquals(0, oneOverMid.compareTo(midOfInverse));
    }

    @Test
    void crossRateViaPivotChainsBothLegsAndRoundsOnce() {
        FxPolicy noMarkup = new FxPolicy(BigDecimal.ZERO, RoundingMode.DOWN, Duration.ofSeconds(30));
        Conversion c = converter.convertForCustomer(Money.of("1000.00", "EUR"), JPY, SNAPSHOT, noMarkup);

        assertEquals(0, new BigDecimal("160.76736").compareTo(c.appliedRate())); // 1.0848 x 148.20
        assertEquals(Money.of("160767", "JPY"), c.target());                       // JPY has 0 decimals
        assertEquals(Money.of("52", "JPY"), c.feeInTarget());                      // mid 160.818704 -> 160819
    }

    @Test
    void staleRatesAreRejected() {
        CurrencyConverter later = new CurrencyConverter(Clock.fixed(RATES_AT.plusSeconds(60), ZoneOffset.UTC));
        assertThrows(IllegalStateException.class,
                () -> later.convertForCustomer(Money.of("10.00", "EUR"), USD, SNAPSHOT, policy));
    }

    @Test
    void missingPairFailsLoudly() {
        assertThrows(IllegalStateException.class,
                () -> converter.convertForCustomer(Money.of("10.00", "EUR"), GBP, SNAPSHOT, policy));
    }

    @Test
    void reportingConversionUsesMidAndHalfEven() {
        Conversion c = converter.convertForReporting(Money.of("1000.00", "EUR"), USD, SNAPSHOT, Duration.ofMinutes(5));
        assertEquals(Money.of("1085.00", "USD"), c.target());
        assertEquals(Money.zero(USD), c.feeInTarget());
    }

    @Test
    void crossedQuoteIsInvalid() {
        assertThrows(IllegalArgumentException.class, () -> FxRate.of("EUR/USD", "1.09", "1.08", "LP-A", RATES_AT));
    }
}
