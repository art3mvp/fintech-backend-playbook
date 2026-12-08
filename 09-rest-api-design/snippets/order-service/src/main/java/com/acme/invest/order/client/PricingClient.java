package com.acme.invest.order.client;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Resilient facade over {@link QuoteApi}.
 * <p>
 * Decoration order (outermost first): Retry -> CircuitBreaker -> HTTP call (with its own timeouts).
 * - Each individual attempt is recorded by the breaker, so a burst of failures opens it quickly.
 * - Once open, the breaker throws CallNotPermittedException, which the retry ignores: we fail in microseconds
 *   instead of piling more load on a dependency that is already down.
 * This is also Resilience4j's default aspect order when you use the annotations (Retry outside CircuitBreaker).
 * <p>
 * Programmatic decoration instead of @Retry/@CircuitBreaker annotations: it works on any object (including the
 * generated QuoteApi proxy), is visible in the code, and is trivial to unit test.
 */
@Component
public class PricingClient {

    private final QuoteApi quoteApi;
    private final Retry retry;
    private final CircuitBreaker circuitBreaker;

    public PricingClient(QuoteApi quoteApi, Retry pricingRetry, CircuitBreakerRegistry breakers) {
        this.quoteApi = quoteApi;
        this.retry = pricingRetry;
        this.circuitBreaker = breakers.circuitBreaker("pricing");   // config from application.yml
    }

    /**
     * @return the quote, or empty if the instrument is unknown to pricing-service (404 is an answer, not a failure)
     * @throws PricingUnavailableException if pricing-service is down, slow, or the breaker is open
     */
    public Optional<QuoteApi.Quote> quote(String isin) {
        Supplier<QuoteApi.Quote> call = () -> quoteApi.getQuote(isin);
        var resilient = Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuitBreaker, call));
        try {
            return Optional.of(resilient.get());
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (HttpClientErrorException e) {
            // Any other 4xx means WE sent a bad request: a bug or a contract drift, not an outage. Do not hide it
            // behind "unavailable" (and the breaker ignores it, see application.yml).
            throw new IllegalStateException("pricing-service rejected our request: " + e.getStatusCode(), e);
        } catch (CallNotPermittedException | ResourceAccessException | RestClientResponseException e) {
            // Translate to OUR vocabulary: callers should not depend on Spring/Resilience4j exception types.
            // The order API maps this to 503 + Retry-After (never 500: it is not our bug).
            throw new PricingUnavailableException(isin, e);
        }
    }

    public static final class PricingUnavailableException extends RuntimeException {
        public PricingUnavailableException(String isin, Throwable cause) {
            super("Price for " + isin + " is currently unavailable", cause);
        }
    }
}
