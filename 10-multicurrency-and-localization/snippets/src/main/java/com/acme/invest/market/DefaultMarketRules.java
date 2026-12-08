package com.acme.invest.market;

import com.acme.invest.i18n.ApiErrorCode;
import com.acme.invest.market.MarketRulesProperties.CountryConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Configuration-driven rules shared by every country. Subclass only for behaviour YAML cannot express. */
public class DefaultMarketRules implements MarketRules {

    private final String country;
    private final CountryConfig config;

    public DefaultMarketRules(String country, CountryConfig config) {
        this.country = country;
        this.config = config;
    }

    @Override
    public String country() {
        return country;
    }

    @Override
    public CountryConfig config() {
        return config;
    }

    @Override
    public List<Violation> checkOrder(OrderCheck order) {
        List<Violation> violations = new ArrayList<>();
        if (!config.offers(order.product())) {
            violations.add(new Violation(ApiErrorCode.PRODUCT_NOT_AVAILABLE_IN_COUNTRY,
                    Map.of("product", order.product().name())));
        }
        boolean fractional = order.quantity().stripTrailingZeros().scale() > 0; // 1.50 -> 1.5 -> scale 1
        if (fractional && !config.fractionalShares()) {
            violations.add(new Violation(ApiErrorCode.PRODUCT_NOT_AVAILABLE_IN_COUNTRY,
                    Map.of("product", "FRACTIONAL_SHARES")));
        }
        return violations;
    }

    @Override
    public List<Violation> checkDeposit(DepositCheck deposit) {
        if (!config.offers(deposit.wrapper())) {
            return List.of(new Violation(ApiErrorCode.PRODUCT_NOT_AVAILABLE_IN_COUNTRY,
                    Map.of("product", deposit.wrapper().name())));
        }
        return List.of();
    }
}
