package com.acme.invest.order.web;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Referenced from SpEL as @accountAccess in @PreAuthorize. Keeping the rule in a bean (instead of a
 * long SpEL string) makes it unit-testable and reusable.
 */
@Component("accountAccess")
public class AccountAccess {

    static final String ACCOUNTS_CLAIM = "account_ids";

    public boolean owns(Authentication authentication, UUID accountId) {
        if (accountId == null || !(authentication instanceof JwtAuthenticationToken jwtAuth)) {
            return false;
        }
        List<String> accounts = jwtAuth.getToken().getClaimAsStringList(ACCOUNTS_CLAIM);
        return accounts != null && accounts.contains(accountId.toString());
    }
}
