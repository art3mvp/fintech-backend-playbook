package com.acme.invest.order.pricing;

import io.micrometer.observation.annotation.Observed;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;

/**
 * Declarative observation with @Observed.
 *
 * Requirements (Spring Boot 3.2+):
 *  - management.observations.annotations.enabled=true
 *  - spring-boot-starter-aop on the classpath (aspectjweaver)
 * Being proxy-based, @Observed does NOT apply to self-invocation (this.method()) or to private
 * methods: the same limitation as @Transactional.
 *
 * The RestClient is built from the auto-configured RestClient.Builder. That builder carries the
 * ObservationRegistry, so the outbound call gets an "http.client.requests" metric, a client span
 * and the W3C "traceparent" header. A client created with RestClient.create() would get none of that.
 */
@Component
public class PricingClient {

    private final RestClient restClient;

    public PricingClient(RestClient.Builder builder) {
        this.restClient = builder.baseUrl("http://pricing-service").build();
    }

    @Observed(name = "acme.pricing.reference.price",
              contextualName = "get-reference-price",
              lowCardinalityKeyValues = {"dependency", "pricing-service"})
    public BigDecimal referencePrice(String isin) {
        // URI template, not string concatenation: the metric "uri" tag stays "/quotes/{isin}"
        // instead of one series per instrument.
        var quote = restClient.get()
                .uri("/quotes/{isin}", isin)
                .retrieve()
                .body(QuoteResponse.class);
        if (quote == null) {
            throw new IllegalStateException("Empty quote from pricing-service");
        }
        return quote.mid();
    }

    public record QuoteResponse(String isin, BigDecimal bid, BigDecimal ask, BigDecimal mid, String currency) {
    }
}
