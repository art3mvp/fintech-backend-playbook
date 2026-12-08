package com.acme.invest.order.domain;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Label;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Currency;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based tests: instead of picking examples, state what must hold for ALL inputs and let
 * the engine generate hundreds of cases (1000 tries by default) and shrink any failure to a
 * minimal counter-example. Ideal for invariants of money arithmetic.
 *
 * <p>Used, for example, when a block trade fill is split across the client accounts of an
 * aggregated order, or a fee is split across legs.
 */
class MoneyAllocationProperties {

    @Property
    @Label("allocation never loses or invents a minor unit")
    void sum_of_shares_equals_the_original(@ForAll("money") Money amount, @ForAll("ratios") List<Integer> ratios) {
        var shares = amount.allocate(ratios);

        var sum = shares.stream().reduce(Money.zero(amount.currency()), Money::plus);
        assertThat(sum).isEqualTo(amount);
    }

    @Property
    @Label("each share is within one minor unit of its exact proportional value")
    void shares_are_fair(@ForAll("money") Money amount, @ForAll("ratios") List<Integer> ratios) {
        var shares = amount.allocate(ratios);
        var total = BigInteger.valueOf(ratios.stream().mapToLong(Integer::longValue).sum());
        var minor = amount.amount().unscaledValue();

        IntStream.range(0, ratios.size()).forEach(i -> {
            // exact share in minor units, as a rational number: minor * ratio / total
            var exact = new BigDecimal(minor.multiply(BigInteger.valueOf(ratios.get(i))))
                    .divide(new BigDecimal(total), 10, java.math.RoundingMode.HALF_EVEN);
            var actual = new BigDecimal(shares.get(i).amount().unscaledValue());
            assertThat(actual.subtract(exact).abs()).isLessThan(BigDecimal.ONE);
        });
    }

    @Property
    @Label("a zero ratio always receives exactly zero")
    void zero_ratio_gets_zero(@ForAll("money") Money amount, @ForAll("ratios") List<Integer> ratios) {
        var shares = amount.allocate(ratios);

        IntStream.range(0, ratios.size())
                .filter(i -> ratios.get(i) == 0)
                .forEach(i -> assertThat(shares.get(i).isZero()).isTrue());
    }

    @Provide
    Arbitrary<Money> money() {
        // Generate minor units and build the amount with the currency's own scale, so EUR (2),
        // JPY (0) and BHD (3) are all exercised. Edge cases such as 0, +-1 and the bounds are
        // injected by jqwik automatically.
        Arbitrary<Currency> currencies = Arbitraries.of("EUR", "USD", "JPY", "BHD").map(Currency::getInstance);
        Arbitrary<Long> minorUnits = Arbitraries.longs().between(-1_000_000_000L, 1_000_000_000L);
        return Combinators.combine(minorUnits, currencies)
                .as((minor, ccy) -> new Money(BigDecimal.valueOf(minor, ccy.getDefaultFractionDigits()), ccy));
    }

    @Provide
    Arbitrary<List<Integer>> ratios() {
        return Arbitraries.integers().between(0, 1_000)
                .list().ofMinSize(1).ofMaxSize(12)
                .filter(list -> list.stream().anyMatch(r -> r > 0)); // precondition of allocate()
    }
}
