package com.acme.invest.flags;

/**
 * Port owned by Acme Invest. Application code depends on this interface, never on a vendor SDK,
 * so we can swap the flag provider (OpenFeature provider, config file, in-memory for tests)
 * without touching business code.
 */
public interface FeatureFlags {

    /**
     * Returns whether the flag is on for this context. Implementations MUST return {@code false}
     * (the safe default) when the provider is unavailable or the flag is unknown.
     */
    boolean isEnabled(FlagKey flag, FlagContext context);
}
