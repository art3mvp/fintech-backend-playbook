package com.acme.invest.order.ratelimit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Distributed token bucket backed by Redis (ElastiCache). One bucket per (account, endpoint class).
 *
 * Why a token bucket: it allows short bursts (a customer placing a basket of 10 orders) while enforcing a
 * sustained rate, which is what both humans and well-behaved bots look like. A fixed window counter
 * lets 2x the limit through at window boundaries; a sliding log is exact but costs memory per request.
 *
 * Failure policy is a business decision, made explicit here:
 *  - FAIL_OPEN for order placement: if Redis is down we would rather accept orders (other layers still protect
 *    us: the API gateway's coarse per-IP limit and the service's own bulkheads) than stop all trading.
 *  - FAIL_CLOSED for expensive or abuse-prone endpoints (login, password reset, statement export).
 */
@Component
public class RedisTokenBucketRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisTokenBucketRateLimiter.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SCRIPT =
            RedisScript.of(new ClassPathResource("scripts/token_bucket.lua"), List.class);

    private final StringRedisTemplate redis;

    public RedisTokenBucketRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public enum FailurePolicy { FAIL_OPEN, FAIL_CLOSED }

    public record Limit(int capacity, double refillPerSecond, FailurePolicy onFailure) { }

    public record Decision(boolean allowed, long remaining, long retryAfterMillis) {
        static Decision allowAll() { return new Decision(true, -1, 0); }
        static Decision denyAll()  { return new Decision(false, 0, 1000); }
    }

    public Decision tryAcquire(String accountId, String endpointClass, Limit limit) {
        // {..} is a Redis Cluster hash tag: all keys of one account land on the same slot.
        String key = "rl:{acct:" + accountId + "}:" + endpointClass;
        try {
            List<?> result = redis.execute(SCRIPT, List.of(key),
                    Integer.toString(limit.capacity()),
                    Double.toString(limit.refillPerSecond()),
                    "1");
            if (result == null || result.size() != 3) {
                throw new IllegalStateException("unexpected script reply: " + result);
            }
            return new Decision(((Long) result.get(0)) == 1L, (Long) result.get(1), (Long) result.get(2));
        } catch (RuntimeException e) {
            // Redis timeout / connection failure. Keep the client timeout on Redis short (tens of ms),
            // otherwise the limiter itself becomes the latency problem it was meant to prevent.
            log.warn("rate limiter unavailable, applying {}: {}", limit.onFailure(), e.toString());
            return limit.onFailure() == FailurePolicy.FAIL_OPEN ? Decision.allowAll() : Decision.denyAll();
        }
    }
}
