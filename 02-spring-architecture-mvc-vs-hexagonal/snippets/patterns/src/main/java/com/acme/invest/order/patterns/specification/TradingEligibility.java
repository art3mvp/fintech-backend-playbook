package com.acme.invest.order.patterns.specification;

import java.util.Set;

/** In-memory specifications for pre-trade eligibility. */
public final class TradingEligibility {

    /** Everything the rules need, gathered by the application service beforehand. */
    public record TradeContext(String accountStatus, boolean instrumentTradable, String isinCountry,
                               Set<String> restrictedCountriesForAccount, boolean complexProduct,
                               boolean appropriatenessTestPassed) {
    }

    private TradingEligibility() {
    }

    public static Specification<TradeContext> accountActive() {
        return c -> "ACTIVE".equals(c.accountStatus());
    }

    public static Specification<TradeContext> instrumentTradable() {
        return TradeContext::instrumentTradable;
    }

    public static Specification<TradeContext> restrictedForAccount() {
        return c -> c.restrictedCountriesForAccount().contains(c.isinCountry());
    }

    /** Complex products may require a passed appropriateness assessment (rules vary by regulator). */
    public static Specification<TradeContext> appropriatenessSatisfied() {
        Specification<TradeContext> notComplex = c -> !c.complexProduct();
        return notComplex.or(TradeContext::appropriatenessTestPassed);
    }

    public static Specification<TradeContext> canTrade() {
        return accountActive()
                .and(instrumentTradable())
                .and(restrictedForAccount().not())
                .and(appropriatenessSatisfied());
    }
}
