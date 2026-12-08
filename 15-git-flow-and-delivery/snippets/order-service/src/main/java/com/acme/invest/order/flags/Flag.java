package com.acme.invest.order.flags;

import java.time.LocalDate;

/**
 * Every flag the order-service knows about, in ONE place, so flags are reviewable in a PR
 * and stale ones are easy to find. A flag that is only a string scattered in the code is
 * how you end up with hundreds of dead toggles.
 *
 * <p>The kind matters because each kind has a different lifetime and owner:
 * <ul>
 *   <li>RELEASE: hides unfinished or not-yet-launched code. Short-lived; must be removed.</li>
 *   <li>OPS: kill switch / degradation lever. Long-lived; flipped by on-call, not by product.</li>
 *   <li>EXPERIMENT: A/B test. Lives for the experiment only.</li>
 *   <li>PERMISSION: entitlement (e.g. a country or client segment). Long-lived business config.</li>
 * </ul>
 */
public enum Flag {

    SMART_ORDER_ROUTING("order.smart-routing", Kind.RELEASE, false, LocalDate.of(2027, 3, 31)),
    FRACTIONAL_SHARES("order.fractional-shares", Kind.PERMISSION, false, null),
    ORDER_PLACEMENT_ENABLED("order.placement-enabled", Kind.OPS, true, null);

    public enum Kind { RELEASE, OPS, EXPERIMENT, PERMISSION }

    private final String key;
    private final Kind kind;
    private final boolean defaultValue;      // used when the flag provider is unreachable: choose the SAFE value
    private final LocalDate removeBy;        // release flags carry a deadline; a test fails once it passes

    Flag(String key, Kind kind, boolean defaultValue, LocalDate removeBy) {
        this.key = key;
        this.kind = kind;
        this.defaultValue = defaultValue;
        this.removeBy = removeBy;
    }

    public String key() { return key; }
    public Kind kind() { return kind; }
    public boolean defaultValue() { return defaultValue; }
    public LocalDate removeBy() { return removeBy; }
}
