package com.acme.invest.market;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/** Spring wiring. The domain classes above stay plain Java so they are unit-testable without a context. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MarketRulesProperties.class)
public class MarketRulesConfig {

    @Bean
    UkMarketRules ukMarketRules(MarketRulesProperties props, UkMarketRules.SubscriptionLedger ledger) {
        return new UkMarketRules(props.forCountry("GB"), ledger);
    }

    @Bean
    MarketRulesRegistry marketRulesRegistry(MarketRulesProperties props, List<MarketRules> specialised) {
        return new MarketRulesRegistry(props, specialised);
    }
}
