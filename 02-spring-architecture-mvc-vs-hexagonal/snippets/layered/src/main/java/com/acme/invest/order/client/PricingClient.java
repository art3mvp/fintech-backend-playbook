package com.acme.invest.order.client;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;

@Component
public class PricingClient {

    private final RestClient restClient;

    public PricingClient(@Qualifier("pricingRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public QuoteResponse getQuote(String isin) {
        return restClient.get().uri("/internal/v1/quotes/{isin}", isin).retrieve().body(QuoteResponse.class);
    }

    public record QuoteResponse(String isin, BigDecimal bid, BigDecimal ask, String currency) {
    }
}
