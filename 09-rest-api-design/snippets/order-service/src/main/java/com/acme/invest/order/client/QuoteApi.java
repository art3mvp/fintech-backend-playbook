package com.acme.invest.order.client;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.time.Instant;

/**
 * Declarative client for pricing-service. Spring generates the implementation (HttpServiceProxyFactory).
 * Pro: the remote contract reads like a Java interface, no boilerplate. Con: cross-cutting behaviour
 * (retry, breaker, fallbacks) still has to be added around it; see {@link PricingClient}.
 * In Spring Framework 7 / Boot 4, @ImportHttpServices can register such interfaces as beans in groups
 * that share one configured client, replacing the manual factory bean.
 */
@HttpExchange(url = "/v1/quotes", accept = "application/json")
public interface QuoteApi {

    @GetExchange("/{isin}")
    Quote getQuote(@PathVariable String isin);

    /** Prices as decimal strings on the wire, exactly like our own API. */
    record Quote(String isin, String bid, String ask, String currency, Instant asOf) {
    }
}
