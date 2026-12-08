package com.acme.invest.fx;

import com.acme.invest.money.Money;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;

/**
 * Converts Money between currencies with an explicit, documented policy.
 *
 * <p>Two use cases with different rules:
 * <ul>
 *   <li>{@link #convertForCustomer}: a real FX trade (customer funds a USD purchase from a EUR wallet).
 *       Uses the customer's side of the quote plus our markup, rounds in OUR documented direction,
 *       and returns the fee so it can be disclosed (costs & charges disclosure).</li>
 *   <li>{@link #convertForReporting}: an indicative valuation ("your portfolio is worth X EUR").
 *       Uses mid, no fee, HALF_EVEN. Nothing is booked.</li>
 * </ul>
 * Both return a {@link Conversion} carrying the snapshot id and the exact rate applied: that record is
 * what gets persisted / put on the event, never just the converted number.
 */
public final class CurrencyConverter {

    /** Business rules, normally bound from configuration per country (see MarketRulesProperties). */
    public record FxPolicy(BigDecimal markupBps, RoundingMode customerRounding, Duration maxRateAge) {
        public FxPolicy {
            if (markupBps.signum() < 0) throw new IllegalArgumentException("negative markup");
        }
    }

    public record Conversion(Money source, Money target, BigDecimal appliedRate, BigDecimal midRate,
                             Money feeInTarget, CurrencyPair pair, String snapshotId, Instant rateAsOf,
                             boolean derivedRate) {
    }

    private static final BigDecimal BPS = new BigDecimal("10000");
    private final Clock clock;

    public CurrencyConverter(Clock clock) {
        this.clock = Objects.requireNonNull(clock); // injected so tests can pin "now" for staleness checks
    }

    public Conversion convertForCustomer(Money source, Currency target, FxSnapshot snapshot, FxPolicy policy) {
        CurrencyPair pair = new CurrencyPair(source.currency(), target);
        FxRate rate = snapshot.rateFor(pair, clock.instant(), policy.maxRateAge());

        // Customer SELLS source (= base of 'pair'), so they get the BID, then we take our markup on top.
        BigDecimal markup = BigDecimal.ONE.subtract(policy.markupBps().divide(BPS));
        BigDecimal applied = rate.bid().multiply(markup, FxRate.RATE_PRECISION);

        // Multiply at full precision and round ONCE at the end, to the target currency's minor unit.
        Money converted = Money.of(source.amount().multiply(applied), target, policy.customerRounding());
        Money atMid = Money.of(source.amount().multiply(rate.mid()), target, RoundingMode.HALF_EVEN);
        Money fee = atMid.minus(converted); // spread + markup + rounding, in target currency, for disclosure

        return new Conversion(source, converted, applied, rate.mid(), fee, pair,
                snapshot.snapshotId(), rate.asOf(), rate.derived());
    }

    public Conversion convertForReporting(Money source, Currency target, FxSnapshot snapshot, Duration maxAge) {
        if (source.currency().equals(target)) {
            return new Conversion(source, source, BigDecimal.ONE, BigDecimal.ONE, Money.zero(target),
                    null, snapshot.snapshotId(), snapshot.asOf(), false);
        }
        CurrencyPair pair = new CurrencyPair(source.currency(), target);
        FxRate rate = snapshot.rateFor(pair, clock.instant(), maxAge);
        BigDecimal mid = rate.mid().round(MathContext.DECIMAL64);
        Money converted = Money.of(source.amount().multiply(mid), target, RoundingMode.HALF_EVEN);
        return new Conversion(source, converted, mid, mid, Money.zero(target), pair,
                snapshot.snapshotId(), rate.asOf(), rate.derived());
    }
}
