package com.acme.invest.order.patterns.factory;

import com.acme.invest.order.domain.model.Money;
import com.acme.invest.order.patterns.decorator.TransactionTaxFeePolicy;
import com.acme.invest.order.patterns.strategy.FeePolicy;
import com.acme.invest.order.patterns.strategy.PercentageWithMinimumFeePolicy;

import java.math.BigDecimal;
import java.util.Set;

/**
 * FACTORY: hides HOW a FeePolicy is assembled (which strategy, which decorators) behind one
 * method. Callers ask for "the policy for this plan in this country" and never `new` concrete
 * classes. In Spring, @Bean methods and FactoryBean are the same idea at container level;
 * static factories (Money.of, Order.newOrder) are the lightweight version in the domain.
 */
public final class FeePolicyFactory {

    public enum PricingPlan { FREE_TIER, STANDARD, ACTIVE_TRADER }

    /** Country-specific inputs (from configuration, refreshed when regulation changes). */
    public record CountryFeeConfig(String countryCode, BigDecimal transactionTaxRate,
                                   Set<String> taxableIsinPrefixes) {
    }

    private FeePolicyFactory() {
    }

    public static FeePolicy create(PricingPlan plan, CountryFeeConfig country, String currency) {
        FeePolicy base = switch (plan) {
            case FREE_TIER -> FeePolicy.flat(Money.of("0", currency));
            case STANDARD -> new PercentageWithMinimumFeePolicy(new BigDecimal("0.0025"), Money.of("1.00", currency));
            case ACTIVE_TRADER -> FeePolicy.flat(Money.of("0.99", currency));
        };
        if (country.transactionTaxRate().signum() == 0) {
            return base;
        }
        return new TransactionTaxFeePolicy(base, country.transactionTaxRate(),
                draft -> country.taxableIsinPrefixes().stream().anyMatch(p -> draft.isin().value().startsWith(p)));
    }
}
