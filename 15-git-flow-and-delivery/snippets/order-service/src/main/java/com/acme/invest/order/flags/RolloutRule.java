package com.acme.invest.order.flags;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Targeting for one flag: on/off, which countries, and what percentage of accounts.
 * Evaluation order: master switch -> country allow-list -> account allow-list -> percentage.
 */
public record RolloutRule(boolean enabled, Set<String> countries, Set<String> allowAccounts, int percentage) {

    public RolloutRule {
        if (percentage < 0 || percentage > 100) {
            throw new IllegalArgumentException("percentage must be 0..100, was " + percentage);
        }
        countries = Set.copyOf(countries);
        allowAccounts = Set.copyOf(allowAccounts);
    }

    public static RolloutRule on()  { return new RolloutRule(true, Set.of(), Set.of(), 100); }
    public static RolloutRule off() { return new RolloutRule(false, Set.of(), Set.of(), 0); }

    boolean matches(String flagKey, FlagContext ctx) {
        if (!enabled) return false;
        if (!countries.isEmpty() && !countries.contains(ctx.countryCode())) return false;
        if (allowAccounts.contains(ctx.accountId())) return true;          // internal staff / beta testers
        return bucket(flagKey, ctx.accountId()) < percentage;
    }

    /**
     * Stable bucket 0..99. Hash flagKey + accountId (not accountId alone) so that the same 10%
     * of accounts is not the guinea pig for every rollout.
     */
    static int bucket(String flagKey, String accountId) {
        var crc = new CRC32();
        crc.update((flagKey + ':' + accountId).getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % 100);
    }
}
