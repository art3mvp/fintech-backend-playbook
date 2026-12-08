package com.acme.invest.portfolio;

import com.acme.invest.fx.CurrencyConverter;
import com.acme.invest.fx.CurrencyConverter.Conversion;
import com.acme.invest.fx.FxSnapshot;
import com.acme.invest.money.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * portfolio-service: values an account in the user's reporting currency.
 *
 * <p>Policy (documented, and the same in the app, statements and tax reports):
 * <ol>
 *   <li>Value each position in its own trading currency: qty x price, rounded HALF_EVEN to minor units.</li>
 *   <li>Sum per currency (exact, no FX yet). These per-currency subtotals are shown to the user too.</li>
 *   <li>Convert each currency SUBTOTAL once, at the snapshot mid, and sum. Converting per subtotal rather
 *       than per position means fewer rounding steps and a total that equals the sum of the displayed lines.</li>
 * </ol>
 */
public final class PortfolioValuation {

    /** Price has its own precision (often 4+ decimals); it only becomes Money after qty x price. */
    public record Position(String isin, BigDecimal quantity, BigDecimal lastPrice, Currency priceCurrency) {
        Money marketValue() {
            return Money.of(quantity.multiply(lastPrice), priceCurrency, RoundingMode.HALF_EVEN);
        }
    }

    public record Valuation(Currency reportingCurrency, Map<Currency, Money> subtotals, Money total,
                            String fxSnapshotId, List<Conversion> conversions) {
    }

    private final CurrencyConverter converter;
    private final Duration maxRateAge;

    public PortfolioValuation(CurrencyConverter converter, Duration maxRateAge) {
        this.converter = converter;
        this.maxRateAge = maxRateAge;
    }

    public Valuation value(List<Position> positions, List<Money> cash, Currency reporting, FxSnapshot snapshot) {
        // Step 1+2: group everything (securities + cash) by currency and sum exactly.
        // TreeMap with a comparator gives a stable, alphabetical order for statements and tests.
        Map<Currency, Money> subtotals = Stream.concat(positions.stream().map(Position::marketValue), cash.stream())
                .collect(Collectors.groupingBy(Money::currency,
                        () -> new TreeMap<>(java.util.Comparator.comparing(Currency::getCurrencyCode)),
                        Collectors.reducing(null, (a, b) -> a == null ? b : a.plus(b))));
        // reducing(identity=null, ...) because there is no currency-agnostic zero Money; each group is non-empty.

        // Step 3: one conversion per currency bucket.
        List<Conversion> conversions = subtotals.values().stream()
                .map(subtotal -> converter.convertForReporting(subtotal, reporting, snapshot, maxRateAge))
                .toList();

        Money total = conversions.stream()
                .map(Conversion::target)
                .reduce(Money.zero(reporting), Money::plus);

        return new Valuation(reporting, Map.copyOf(subtotals), total, snapshot.snapshotId(), conversions);
    }

    // ------------------------------------------------------------------------------------------------
    // FX P&L. A EUR-based investor holding a USD stock has two sources of profit: the price and the rate.
    // fx = reporting-currency units per 1 unit of instrument currency (e.g. EUR per USD).
    // ------------------------------------------------------------------------------------------------

    public record PnlBreakdown(Money pricePnl, Money fxPnl, Money total) {
    }

    /**
     * Unrealised (position still open) P&L in reporting currency, split into price effect and FX effect:
     * <pre>
     *   total = q*p1*fx1 - q*p0*fx0
     *   price = q*(p1 - p0)*fx1      (price move, valued at today's rate)
     *   fx    = q*p0*(fx1 - fx0)     (rate move on the original cost)
     * </pre>
     * price + fx == total exactly before rounding; we round the two components and derive total from them,
     * so the numbers shown to the user always add up.
     */
    public static PnlBreakdown unrealised(BigDecimal qty, BigDecimal p0, BigDecimal fx0,
                                          BigDecimal p1, BigDecimal fx1, Currency reporting) {
        Money price = Money.of(qty.multiply(p1.subtract(p0)).multiply(fx1), reporting, RoundingMode.HALF_EVEN);
        Money fx = Money.of(qty.multiply(p0).multiply(fx1.subtract(fx0)), reporting, RoundingMode.HALF_EVEN);
        return new PnlBreakdown(price, fx, price.plus(fx));
    }

    /**
     * Realised P&L on a sale: the proceeds were actually received at the sale-date rate, and the cost was
     * actually paid at the purchase-date rate. Same formula, but the inputs are booked rates (from the
     * trade's stored Conversion), never today's rates. Once realised, it does not move any more.
     */
    public static PnlBreakdown realised(BigDecimal qtySold, BigDecimal buyPrice, BigDecimal buyFx,
                                        BigDecimal sellPrice, BigDecimal sellFx, Currency reporting) {
        return unrealised(qtySold, buyPrice, buyFx, sellPrice, sellFx, reporting);
    }
}
