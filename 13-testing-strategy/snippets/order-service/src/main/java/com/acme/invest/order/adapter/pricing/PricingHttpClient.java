package com.acme.invest.order.adapter.pricing;

import com.acme.invest.order.application.Quote;
import com.acme.invest.order.application.QuoteProvider;
import com.acme.invest.order.domain.Money;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;

/** Outbound adapter to pricing-service. Under test in PricingClientWireMockTest and PricingClientPactTest. */
public class PricingHttpClient implements QuoteProvider {

    private final RestClient http;

    /** The RestClient comes pre-configured (base URL, timeouts) so tests can point it at WireMock or Pact. */
    public PricingHttpClient(RestClient http) {
        this.http = http;
    }

    record QuoteDto(String isin, BigDecimal bid, BigDecimal ask, String currency, Instant asOf) {}

    @Override
    public Quote latestQuote(String isin) {
        try {
            var dto = http.get()
                    .uri("/v1/quotes/{isin}", isin)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .onStatus(status -> status.value() == 404, (req, res) -> {
                        throw new UnknownInstrumentException(isin);
                    })
                    .onStatus(HttpStatusCode::is5xxServerError, (req, res) -> {
                        throw new PricingUnavailableException("pricing-service answered " + res.getStatusCode(), null);
                    })
                    .body(QuoteDto.class);
            return new Quote(dto.isin(), Money.of(dto.bid().toPlainString(), dto.currency()),
                    Money.of(dto.ask().toPlainString(), dto.currency()), dto.asOf());
        } catch (ResourceAccessException e) { // connect/read timeout, connection refused
            throw new PricingUnavailableException("pricing-service unreachable", e);
        }
    }

    public static class UnknownInstrumentException extends RuntimeException {
        public UnknownInstrumentException(String isin) { super("Unknown instrument " + isin); }
    }

    public static class PricingUnavailableException extends RuntimeException {
        public PricingUnavailableException(String message, Throwable cause) { super(message, cause); }
    }
}
