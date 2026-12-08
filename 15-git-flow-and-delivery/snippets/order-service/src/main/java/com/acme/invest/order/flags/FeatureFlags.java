package com.acme.invest.order.flags;

/**
 * The application depends on this tiny interface, not on a vendor SDK. Implementations:
 * an in-memory/config one for tests and local runs, and an adapter over the real provider
 * (OpenFeature with LaunchDarkly/Unleash/flagd, AWS AppConfig, ...) in deployed environments.
 */
public interface FeatureFlags {

    boolean isEnabled(Flag flag, FlagContext context);

    default boolean isEnabled(Flag flag) {
        return isEnabled(flag, FlagContext.system());
    }
}
