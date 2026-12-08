package com.acme.invest.order.pricing;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * HTTP interface client (Spring Framework 6+). The implementation is a runtime proxy created by
 * HttpServiceProxyFactory over a RestClient (see HttpClientsConfig). Boot 4 can also create it
 * declaratively with @ImportHttpServices and spring.http.serviceclient.<group>.* properties.
 */
@HttpExchange("/api/v1/quotes")
public interface PricingClient {

    @GetExchange("/{isin}")
    Quote latestQuote(@PathVariable String isin);
}
