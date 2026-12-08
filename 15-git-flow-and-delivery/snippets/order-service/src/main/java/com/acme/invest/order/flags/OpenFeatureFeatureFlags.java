package com.acme.invest.order.flags;

import dev.openfeature.sdk.Client;
import dev.openfeature.sdk.ImmutableContext;
import dev.openfeature.sdk.Value;

import java.util.Map;

/**
 * Adapter over the OpenFeature Java SDK (dev.openfeature:sdk), the CNCF vendor-neutral API.
 * The concrete provider (LaunchDarkly, Unleash, flagd, AWS AppConfig via a community provider...)
 * is registered once at startup with OpenFeatureAPI.getInstance().setProviderAndWait(provider).
 *
 * Requires dev.openfeature:sdk on the classpath (written against the 1.x API; check the SDK docs).
 */
public final class OpenFeatureFeatureFlags implements FeatureFlags {

    private final Client client;

    public OpenFeatureFeatureFlags(Client client) {
        this.client = client;
    }

    @Override
    public boolean isEnabled(Flag flag, FlagContext context) {
        var evalContext = new ImmutableContext(
                context.accountId(),                                   // targeting key -> stable bucketing
                Map.of("country", new Value(context.countryCode())));
        // The SDK returns the default on provider errors/timeouts instead of throwing:
        // the declared safe default is what keeps orders flowing during a flag-service outage.
        return client.getBooleanValue(flag.key(), flag.defaultValue(), evalContext);
    }
}
