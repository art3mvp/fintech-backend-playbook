package com.acme.invest.flags;

import dev.openfeature.sdk.Client;
import dev.openfeature.sdk.OpenFeatureAPI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class FeatureFlagConfig {

    /**
     * The provider is set elsewhere at startup (e.g. {@code OpenFeatureAPI.getInstance()
     * .setProviderAndWait(provider)}) with whatever provider the platform team runs.
     * Here we only expose a named client for this service.
     */
    @Bean
    public Client openFeatureClient() {
        return OpenFeatureAPI.getInstance().getClient("order-service");
    }
}
