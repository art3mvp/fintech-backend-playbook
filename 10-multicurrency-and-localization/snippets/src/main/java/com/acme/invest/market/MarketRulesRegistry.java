package com.acme.invest.market;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Lookup of the strategy for a country. Every onboarded country (a key in markets.yaml) gets
 * DefaultMarketRules unless a specialised strategy bean for that country exists.
 * Startup fails if a specialised bean refers to a country that has no configuration.
 */
public final class MarketRulesRegistry {

    private final Map<String, MarketRules> byCountry;

    public MarketRulesRegistry(MarketRulesProperties properties, List<MarketRules> specialised) {
        Map<String, MarketRules> overrides = specialised.stream()
                .collect(Collectors.toMap(MarketRules::country, Function.identity())); // duplicate -> fails fast
        overrides.keySet().forEach(properties::forCountry); // throws for a strategy without configuration
        this.byCountry = properties.countries().entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        e -> overrides.getOrDefault(e.getKey(), new DefaultMarketRules(e.getKey(), e.getValue()))));
    }

    public MarketRules forCountry(String iso2) {
        MarketRules rules = byCountry.get(iso2);
        if (rules == null) throw new IllegalArgumentException("Country not onboarded: " + iso2);
        return rules;
    }
}
