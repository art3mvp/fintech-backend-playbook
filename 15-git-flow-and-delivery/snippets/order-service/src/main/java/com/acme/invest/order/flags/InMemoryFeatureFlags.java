package com.acme.invest.order.flags;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Config-backed implementation: good for tests, local runs and small services that reload
 * rules from a config source. Rules can be replaced at runtime (e.g. on a config refresh event)
 * without a redeploy, which is the whole point of a flag.
 */
public final class InMemoryFeatureFlags implements FeatureFlags {

    private final Map<Flag, RolloutRule> rules = new ConcurrentHashMap<>();

    public InMemoryFeatureFlags(Map<Flag, RolloutRule> initial) {
        rules.putAll(initial);
    }

    public void update(Flag flag, RolloutRule rule) {
        rules.put(flag, rule);
    }

    @Override
    public boolean isEnabled(Flag flag, FlagContext context) {
        var rule = rules.get(flag);
        if (rule == null) {
            return flag.defaultValue();                 // unknown/unconfigured -> the declared safe default
        }
        return rule.matches(flag.key(), context);
    }
}
