package com.acme.invest.portfolio;

import com.acme.invest.fx.CurrencyConverter;
import com.acme.invest.fx.FxRate;
import com.acme.invest.fx.FxSnapshot;
import com.acme.invest.money.Money;
import com.acme.invest.portfolio.PortfolioValuation.PnlBreakdown;
import com.acme.invest.portfolio.PortfolioValuation.Position;
import com.acme.invest.portfolio.PortfolioValuation.Valuation;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PortfolioValuationTest {

    static final Currency EUR = Currency.getInstance("EUR");
    static final Currency USD = Currency.getInstance("USD");
    static final Currency JPY = Currency.getInstance("JPY");
    static final Instant NOW = Instant.parse("2026-03-09T16:00:00Z");

    final FxSnapshot snapshot = FxSnapshot.of("fx-snap-9001", NOW, USD,
            FxRate.of("EUR/USD", "1.0848", "1.0852", "LP-A", NOW),
            FxRate.of("USD/JPY", "148.20", "148.24", "LP-A", NOW));

    final PortfolioValuation valuation = new PortfolioValuation(
            new CurrencyConverter(Clock.fixed(NOW, ZoneOffset.UTC)), Duration.ofMinutes(5));

    @Test
    void valuesEachCurrencyBucketThenConvertsOnce() {
        List<Position> positions = List.of(
                new Position("US0378331005", new BigDecimal("10"), new BigDecimal("189.4567"), USD), // 1894.567 -> 1894.57
                new Position("DE0007164600", new BigDecimal("2.5"), new BigDecimal("201.30"), EUR),  // fractional share
                new Position("JP3633400001", new BigDecimal("100"), new BigDecimal("2850.5"), JPY)); // 285050
        List<Money> cash = List.of(Money.of("1000.00", "EUR"), Money.of("105.43", "USD"));

        Valuation v = valuation.value(positions, cash, EUR, snapshot);

        assertEquals(Map.of(
                EUR, Money.of("1503.25", "EUR"),
                USD, Money.of("2000.00", "USD"),
                JPY, Money.of("285050", "JPY")), v.subtotals());
        // USD 2000.00 x 0.92165901749144.. = 1843.32 ; JPY 285050 via USD cross = 1772.49 ; + EUR 1503.25
        assertEquals(Money.of("5119.06", "EUR"), v.total());
        assertEquals("fx-snap-9001", v.fxSnapshotId());
        assertEquals(3, v.conversions().size());
    }

    @Test
    void unrealisedPnlSplitsIntoPriceAndFxEffects() {
        // Bought 10 @ 150 USD when 1 USD = 0.90 EUR; now 180 USD and 1 USD = 0.95 EUR
        PnlBreakdown pnl = PortfolioValuation.unrealised(new BigDecimal("10"),
                new BigDecimal("150"), new BigDecimal("0.90"),
                new BigDecimal("180"), new BigDecimal("0.95"), EUR);
        assertEquals(Money.of("285.00", "EUR"), pnl.pricePnl()); // 10 x 30 x 0.95
        assertEquals(Money.of("75.00", "EUR"), pnl.fxPnl());     // 10 x 150 x 0.05
        assertEquals(Money.of("360.00", "EUR"), pnl.total());    // 1710 - 1350
    }

    @Test
    void fxCanTurnAPriceGainIntoALoss() {
        // Stock up 5% in USD, but USD down 10% against EUR
        PnlBreakdown pnl = PortfolioValuation.unrealised(new BigDecimal("10"),
                new BigDecimal("100"), new BigDecimal("0.95"),
                new BigDecimal("105"), new BigDecimal("0.855"), EUR);
        assertEquals(Money.of("42.75", "EUR"), pnl.pricePnl());
        assertEquals(Money.of("-95.00", "EUR"), pnl.fxPnl());
        assertEquals(Money.of("-52.25", "EUR"), pnl.total());
    }
}
