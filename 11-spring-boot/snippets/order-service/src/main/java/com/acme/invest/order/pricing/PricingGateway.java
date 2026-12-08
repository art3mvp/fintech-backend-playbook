package com.acme.invest.order.pricing;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.stereotype.Component;

/**
 * Resilience4j annotations are applied by Spring AOP proxies, so they are only active when the
 * method is called from ANOTHER bean (same self-invocation rule as @Transactional).
 *
 * Default aspect order: Retry wraps CircuitBreaker (Retry is outermost). That is why the fallback
 * sits on @Retry and not on @CircuitBreaker: a fallback on the circuit breaker would convert
 * every failure into PricingUnavailableException BEFORE Retry could see the original IOException,
 * so nothing would ever be retried. With the circuit open, CallNotPermittedException is listed in
 * retry ignore-exceptions (application.yml) so we fail fast instead of retrying against an open breaker.
 */
@Component
public class PricingGateway {

    private final PricingClient client;

    public PricingGateway(PricingClient client) {
        this.client = client;
    }

    @Retry(name = "pricing", fallbackMethod = "quoteUnavailable")
    @CircuitBreaker(name = "pricing")
    public Quote latestQuote(String isin) {
        return client.latestQuote(isin);
    }

    // Fail closed: for a broker, pricing an order with a guessed or cached price is worse than a 503.
    @SuppressWarnings("unused")
    private Quote quoteUnavailable(String isin, Throwable cause) {
        throw new PricingUnavailableException(isin, cause);
    }
}
