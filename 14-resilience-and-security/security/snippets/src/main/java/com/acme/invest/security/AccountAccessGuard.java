package com.acme.invest.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Object-level authorisation: "does this account belong to the caller?" Referenced from SpEL as @accountAccess.
 *
 * The caller's identity comes ONLY from the verified token (sub claim = customerId), never from a request
 * header, query parameter or body field: anything the client sends can be forged.
 *
 * Joint accounts and delegated access (a power of attorney, a parent managing a junior account) are modelled as
 * rows in account_holders with a role, so the check stays a single indexed lookup.
 *
 * Caching: a short-lived cache (seconds) is acceptable; holder changes are rare. Never cache negative results
 * for long, or a newly opened account looks inaccessible.
 */
@Component("accountAccess")
public class AccountAccessGuard {

    private final JdbcTemplate jdbc;

    public AccountAccessGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean canTrade(Authentication authentication, UUID accountId) {
        return hasRole(authentication, accountId, "OWNER", "TRADER");
    }

    public boolean canView(Authentication authentication, UUID accountId) {
        return hasRole(authentication, accountId, "OWNER", "TRADER", "VIEWER");
    }

    private boolean hasRole(Authentication authentication, UUID accountId, String... roles) {
        if (!(authentication instanceof JwtAuthenticationToken jwtAuth) || accountId == null) {
            return false; // fail closed: unknown principal types get nothing
        }
        String customerId = jwtAuth.getToken().getSubject();
        Integer matches = jdbc.queryForObject("""
                SELECT count(*) FROM account_holders
                 WHERE account_id = ? AND customer_id = ? AND role = ANY (?) AND revoked_at IS NULL
                """, Integer.class, accountId, customerId, roles);
        return matches != null && matches > 0;
    }
}
