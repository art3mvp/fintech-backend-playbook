package com.acme.invest.order.api;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Object-level authorization (OWASP API1:2023, BOLA).
 * <p>
 * Scopes answer "may this client call the orders API at all?". They do NOT answer "may this user touch
 * account 42?". That second check must happen on every request that names an object id, in code, close to
 * the data. Here the identity provider puts the customer's account ids into a custom claim; in a larger system
 * this would be a call to an entitlement service (cached) instead.
 */
@Component
public class AccountAccessPolicy {

    static final String ACCOUNTS_CLAIM = "acme_accounts";

    public boolean canAccess(Jwt jwt, String accountId) {
        List<String> accounts = jwt.getClaimAsStringList(ACCOUNTS_CLAIM);
        return accounts != null && accounts.contains(accountId);
    }
}
