package com.acme.invest.flags;

import java.time.LocalDate;

/**
 * Every release flag is declared here with an owner and a planned removal date, so stale flags
 * are visible in code review and can be found by a simple test or a scheduled check.
 */
public enum FlagKey {

    RECURRING_INVESTMENTS("recurring-investments.enabled", "orders-team", LocalDate.of(2027, 6, 30));

    private final String key;
    private final String owner;
    private final LocalDate removeBy;

    FlagKey(String key, String owner, LocalDate removeBy) {
        this.key = key;
        this.owner = owner;
        this.removeBy = removeBy;
    }

    public String key() { return key; }
    public String owner() { return owner; }
    public LocalDate removeBy() { return removeBy; }
}
