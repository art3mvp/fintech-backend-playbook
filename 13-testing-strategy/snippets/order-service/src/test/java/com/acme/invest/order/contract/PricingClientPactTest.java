package com.acme.invest.order.contract;

import au.com.dius.pact.consumer.MockServer;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.dsl.PactDslWithProvider;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.core.model.V4Pact;
import au.com.dius.pact.core.model.annotations.Pact;
import com.acme.invest.order.adapter.pricing.PricingHttpClient;
import com.acme.invest.order.domain.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.web.client.RestClient;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Consumer-driven contract, consumer side (order-service consumes pricing-service).
 *
 * <ol>
 *   <li>This test runs our REAL client against a Pact mock server and records the interactions
 *       we rely on into a pact file (target/pacts/order-service-pricing-service.json).</li>
 *   <li>CI publishes the pact to a Pact Broker, tagged with our branch/version.</li>
 *   <li>pricing-service's build replays every consumer's pact against its real API (provider
 *       verification) and fails if it would break us.</li>
 *   <li>can-i-deploy asks the broker whether this exact version is compatible with what is
 *       deployed in the target environment.</li>
 * </ol>
 * Matchers (stringMatcher, stringType) describe the SHAPE we need, not exact values, so the
 * provider is free to return any valid quote. Only fields we actually read are declared: the
 * provider may add fields without breaking anyone.
 */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "pricing-service")
class PricingClientPactTest {

    private static final String DECIMAL = "\\d+\\.\\d{2}";
    private static final String ISO_INSTANT = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z";

    @Pact(consumer = "order-service")
    V4Pact quoteForKnownInstrument(PactDslWithProvider builder) {
        return builder
                .given("instrument US0378331005 is quoted in USD")      // provider state: set up by the provider test
                .uponReceiving("a request for the latest quote")
                    .path("/v1/quotes/US0378331005")
                    .method("GET")
                    .headers(Map.of("Accept", "application/json"))
                .willRespondWith()
                    .status(200)
                    .headers(Map.of("Content-Type", "application/json"))
                    .body(new PactDslJsonBody()
                            .stringValue("isin", "US0378331005")
                            .stringMatcher("bid", DECIMAL, "189.99")   // decimals as strings: no float rounding on the wire
                            .stringMatcher("ask", DECIMAL, "190.01")
                            .stringMatcher("currency", "[A-Z]{3}", "USD")
                            .stringMatcher("asOf", ISO_INSTANT, "2026-03-02T14:30:00Z"))
                .toPact(V4Pact.class);
    }

    @Pact(consumer = "order-service")
    V4Pact quoteForUnknownInstrument(PactDslWithProvider builder) {
        return builder
                .given("instrument XX0000000000 does not exist")
                .uponReceiving("a request for the quote of an unknown instrument")
                    .path("/v1/quotes/XX0000000000")
                    .method("GET")
                .willRespondWith()
                    .status(404)
                .toPact(V4Pact.class);
    }

    @Test
    @PactTestFor(pactMethod = "quoteForKnownInstrument")
    void parses_a_quote(MockServer mockServer) {
        var client = new PricingHttpClient(RestClient.create(mockServer.getUrl()));

        var quote = client.latestQuote("US0378331005");

        assertThat(quote.ask()).isEqualTo(Money.of("190.01", "USD"));
    }

    @Test
    @PactTestFor(pactMethod = "quoteForUnknownInstrument")
    void maps_404_to_unknown_instrument(MockServer mockServer) {
        var client = new PricingHttpClient(RestClient.create(mockServer.getUrl()));

        assertThatThrownBy(() -> client.latestQuote("XX0000000000"))
                .isInstanceOf(PricingHttpClient.UnknownInstrumentException.class);
    }
}
