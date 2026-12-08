package com.acme.invest.order.flags;

import dev.openfeature.sdk.OpenFeatureAPI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.Map;

/**
 * Spring wiring (Spring Boot 3.x). Tests and local runs get the in-memory implementation with
 * everything in its declared default state; deployed environments get the OpenFeature adapter.
 * The provider itself is registered elsewhere at startup (setProviderAndWait) so a slow flag
 * service is visible as a readiness problem, not as random latency on the first orders.
 */
@Configuration(proxyBeanMethods = false)
public class FeatureFlagsConfig {

    @Bean
    @Profile({"local", "test"})
    FeatureFlags inMemoryFeatureFlags() {
        return new InMemoryFeatureFlags(Map.of());     // empty map -> every flag returns Flag.defaultValue()
    }

    @Bean
    @Profile("!local & !test")
    FeatureFlags openFeatureFlags() {
        return new OpenFeatureFeatureFlags(OpenFeatureAPI.getInstance().getClient("order-service"));
    }
}
