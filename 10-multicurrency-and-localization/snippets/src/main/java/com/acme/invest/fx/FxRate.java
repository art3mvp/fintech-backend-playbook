package com.acme.invest.fx;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;

/**
 * A two-way quote for one currency pair, with its provenance.
 *
 * <ul>
 *   <li>{@code bid}: the price at which the liquidity provider BUYS the base currency
 *       (what a customer SELLING base receives, in quote currency per unit of base).</li>
 *   <li>{@code ask}: the price at which the liquidity provider SELLS the base currency.</li>
 *   <li>{@code source} and {@code asOf}: where the number came from and when it was observed.
 *       Without these, a conversion cannot be explained to a customer, an auditor or a regulator.</li>
 *   <li>{@code derived}: true if this rate was computed (inverse or cross) rather than received.</li>
 * </ul>
 */
public record FxRate(CurrencyPair pair, BigDecimal bid, BigDecimal ask, String source, Instant asOf, boolean derived) {

    /** Precision for derived rates. 1/x is usually non-terminating, so we MUST pick a precision. */
    public static final MathContext RATE_PRECISION = new MathContext(16, RoundingMode.HALF_EVEN);

    public FxRate {
        Objects.requireNonNull(pair);
        Objects.requireNonNull(source);
        Objects.requireNonNull(asOf);
        if (bid.signum() <= 0 || ask.signum() <= 0) throw new IllegalArgumentException("Rates must be positive");
        if (bid.compareTo(ask) > 0) throw new IllegalArgumentException("Crossed quote: bid > ask for " + pair);
    }

    public static FxRate of(String pair, String bid, String ask, String source, Instant asOf) {
        return new FxRate(CurrencyPair.parse(pair), new BigDecimal(bid), new BigDecimal(ask), source, asOf, false);
    }

    /** Mid = (bid + ask) / 2. Dividing by 2 always terminates, so no MathContext is needed. */
    public BigDecimal mid() {
        return bid.add(ask).divide(BigDecimal.TWO);
    }

    public BigDecimal spread() {
        return ask.subtract(bid);
    }

    /**
     * QUOTE/BASE from BASE/QUOTE. Note the sides SWAP: the new bid is 1/ask, the new ask is 1/bid.
     * (If you can sell 1 EUR for 1.0848 USD, then you buy 1 USD for 1/1.0848 EUR: that is the USD/EUR ask.)
     * The result is rounded to RATE_PRECISION, so inverse().inverse() is NOT guaranteed to equal this rate:
     * persist the rate you actually used instead of recomputing it later.
     */
    public FxRate inverse() {
        return new FxRate(pair.inverse(),
                BigDecimal.ONE.divide(ask, RATE_PRECISION),
                BigDecimal.ONE.divide(bid, RATE_PRECISION),
                source, asOf, true);
    }

    /**
     * Cross through a pivot: (A/P) x (P/B) = A/B. Bid with bid, ask with ask (both legs at the customer's
     * worse side). The combined spread is wider than either leg, which is the real cost of having no direct market.
     */
    public FxRate cross(FxRate other) {
        if (!pair.quote().equals(other.pair.base())) {
            throw new IllegalArgumentException("Cannot chain " + pair + " with " + other.pair);
        }
        return new FxRate(new CurrencyPair(pair.base(), other.pair.quote()),
                bid.multiply(other.bid, RATE_PRECISION),
                ask.multiply(other.ask, RATE_PRECISION),
                source + "+" + other.source,
                asOf.isBefore(other.asOf) ? asOf : other.asOf, // a cross is only as fresh as its stalest leg
                true);
    }
}
