package com.acme.invest.order.ratelimit;

import com.acme.invest.order.ratelimit.RedisTokenBucketRateLimiter.FailurePolicy;
import com.acme.invest.order.ratelimit.RedisTokenBucketRateLimiter.Limit;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Applies the per-customer limit to order placement. Registered for POST /v1/accounts/{accountId}/orders
 * via a WebMvcConfigurer (not shown).
 *
 * Keyed on the authenticated principal, not the IP: many customers share a mobile carrier NAT, and an
 * attacker rotates IPs cheaply. IP-based limits belong at the edge (API gateway / WAF) as a coarse first layer.
 */
public class OrderRateLimitInterceptor implements HandlerInterceptor {

    // 10 burst, 2/s sustained: generous for humans and for a basket, tight for a runaway script.
    private static final Limit PLACE_ORDER = new Limit(10, 2.0, FailurePolicy.FAIL_OPEN);

    private final RedisTokenBucketRateLimiter limiter;

    public OrderRateLimitInterceptor(RedisTokenBucketRateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return true; // unauthenticated requests are rejected by the security filter chain before here
        }
        var decision = limiter.tryAcquire(auth.getName(), "place-order", PLACE_ORDER);
        if (decision.allowed()) {
            return true;
        }
        long retryAfterSeconds = Math.max(1, (decision.retryAfterMillis() + 999) / 1000);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Long.toString(retryAfterSeconds)); // tells good clients when to come back
        return false;
    }
}
