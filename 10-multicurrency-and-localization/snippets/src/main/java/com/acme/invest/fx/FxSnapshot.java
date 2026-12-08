package com.acme.invest.fx;

import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * An immutable, identified set of rates observed together (e.g. "the 16:00 London fixing" or "pricing-service
 * snapshot #8812"). Every conversion records the snapshotId it used, so months later we can answer
 * "why did I get 921.66 EUR?" by replaying the exact same rates.
 *
 * <p>pricing-service publishes snapshots on {@code prices.v1}; consumers store them (append-only) and never mutate.
 */
public record FxSnapshot(String snapshotId, Instant asOf, Map<CurrencyPair, FxRate> rates, Currency pivot) {

    public FxSnapshot {
        rates = Map.copyOf(rates);
    }

    public static FxSnapshot of(String snapshotId, Instant asOf, Currency pivot, FxRate... rates) {
        return new FxSnapshot(snapshotId, asOf,
                java.util.Arrays.stream(rates).collect(Collectors.toMap(FxRate::pair, Function.identity())), pivot);
    }

    /**
     * Resolution order: direct quote, inverse of a direct quote, cross via the pivot (each leg itself
     * direct or inverse). Rates older than maxAge are rejected: converting at a stale rate is a silent loss.
     */
    public FxRate rateFor(CurrencyPair wanted, Instant now, Duration maxAge) {
        FxRate rate = find(wanted)
                .or(() -> viaPivot(wanted))
                .orElseThrow(() -> new IllegalStateException("No rate for " + wanted + " in snapshot " + snapshotId));
        if (rate.asOf().isBefore(now.minus(maxAge))) {
            throw new IllegalStateException("Stale rate " + wanted + " as of " + rate.asOf() + " in snapshot " + snapshotId);
        }
        return rate;
    }

    private Optional<FxRate> find(CurrencyPair pair) {
        return Optional.ofNullable(rates.get(pair))
                .or(() -> Optional.ofNullable(rates.get(pair.inverse())).map(FxRate::inverse));
    }

    private Optional<FxRate> viaPivot(CurrencyPair wanted) {
        if (wanted.base().equals(pivot) || wanted.quote().equals(pivot)) return Optional.empty();
        return find(new CurrencyPair(wanted.base(), pivot))
                .flatMap(leg1 -> find(new CurrencyPair(pivot, wanted.quote())).map(leg1::cross));
    }
}
