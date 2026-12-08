package com.acme.invest.order.client;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;

/** Thin HTTP client. The service consumes its DTO directly: portfolio's contract leaks into
 *  order logic (no anti-corruption layer). */
@Component
public class PortfolioClient {

    private final RestClient restClient;

    public PortfolioClient(@Qualifier("portfolioRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public BuyingPowerResponse getBuyingPower(String accountId, String isin, String currency) {
        return restClient.get()
                .uri("/internal/v1/accounts/{accountId}/buying-power?isin={isin}&currency={ccy}",
                        accountId, isin, currency)
                .retrieve()
                .body(BuyingPowerResponse.class);
    }

    public record BuyingPowerResponse(String accountId, BigDecimal availableCash, String currency,
                                      BigDecimal sellableQuantity) {
    }
}
