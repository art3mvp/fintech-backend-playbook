package com.acme.invest.flags;

import java.util.Objects;

/**
 * What the flag provider may target on. Deliberately small: an opaque account id (the targeting
 * key, so percentage rollouts are sticky per account), the country and whether the account belongs
 * to a staff member (internal pilot). No names, emails or balances: flag providers are often
 * third-party services and must not receive personal data they do not need.
 */
public record FlagContext(String accountId, String countryCode, boolean staff) {

    public FlagContext {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(countryCode, "countryCode");
    }
}
