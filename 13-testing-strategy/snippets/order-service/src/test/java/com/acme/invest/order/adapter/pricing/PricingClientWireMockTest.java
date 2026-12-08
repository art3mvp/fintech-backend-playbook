package com.acme.invest.order.adapter.pricing;

import com.acme.invest.order.domain.Money;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Outbound HTTP adapter against a real HTTP server (WireMock) instead of a mocked RestClient.
 * Mocking RestClient's fluent API would test nothing useful; WireMock exercises the real client,
 * JSON mapping, status handling, timeouts and network faults.
 *
 * <p>WireMock proves OUR assumptions about pricing-service. Whether pricing-service actually
 * behaves like this is what the Pact contract (PricingClientPactTest) is for.
 */
class PricingClientWireMockTest {

    @RegisterExtension
    static WireMockExtension pricing = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort()) // never a fixed port: parallel builds would collide
            .build();                                 // stubs are reset before each test

    private PricingHttpClient client;

    @BeforeEach
    void setUp() {
        var jdk = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build();
        var factory = new JdkClientHttpRequestFactory(jdk);
        factory.setReadTimeout(Duration.ofMillis(500)); // same budget as production config
        client = new PricingHttpClient(RestClient.builder()
                .baseUrl(pricing.getRuntimeInfo().getHttpBaseUrl())
                .requestFactory(factory)
                .build());
    }

    @Test
    void maps_a_quote() {
        pricing.stubFor(get(urlPathEqualTo("/v1/quotes/US0378331005"))
                .willReturn(okJson("""
                        {"isin":"US0378331005","bid":"189.99","ask":"190.01",
                         "currency":"USD","asOf":"2026-03-02T14:30:00Z"}
                        """)));

        var quote = client.latestQuote("US0378331005");

        assertThat(quote.ask()).isEqualTo(Money.of("190.01", "USD"));
        assertThat(quote.asOf()).isEqualTo(Instant.parse("2026-03-02T14:30:00Z"));
        pricing.verify(getRequestedFor(urlPathEqualTo("/v1/quotes/US0378331005"))
                .withHeader("Accept", equalTo("application/json")));
    }

    @Test
    void a_price_with_more_decimals_than_the_currency_allows_fails_loudly_instead_of_rounding() {
        // Documents a deliberate limitation: Money uses the currency scale (2 for USD).
        // A sub-cent price must be an explicit design decision (a Price type), never silent rounding.
        pricing.stubFor(get(urlPathEqualTo("/v1/quotes/US0378331005"))
                .willReturn(okJson("""
                        {"isin":"US0378331005","bid":"189.9950","ask":"190.0050",
                         "currency":"USD","asOf":"2026-03-02T14:30:00Z"}
                        """)));

        assertThatThrownBy(() -> client.latestQuote("US0378331005"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("decimals");
    }

    @Test
    void unknown_isin_is_a_domain_error_not_a_generic_failure() {
        pricing.stubFor(get(urlPathEqualTo("/v1/quotes/XX0000000000")).willReturn(notFound()));

        assertThatThrownBy(() -> client.latestQuote("XX0000000000"))
                .isInstanceOf(PricingHttpClient.UnknownInstrumentException.class);
    }

    @Test
    void server_error_is_reported_as_pricing_unavailable() {
        pricing.stubFor(get(urlPathEqualTo("/v1/quotes/US0378331005")).willReturn(serviceUnavailable()));

        assertThatThrownBy(() -> client.latestQuote("US0378331005"))
                .isInstanceOf(PricingHttpClient.PricingUnavailableException.class)
                .hasMessageContaining("503");
    }

    @Test
    void a_slow_pricing_service_fails_fast_instead_of_blocking_order_placement() {
        pricing.stubFor(get(urlPathEqualTo("/v1/quotes/US0378331005"))
                .willReturn(okJson("{}").withFixedDelay(2_000))); // 4x our read timeout

        var started = System.nanoTime();
        assertThatThrownBy(() -> client.latestQuote("US0378331005"))
                .isInstanceOf(PricingHttpClient.PricingUnavailableException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(1_500));
    }

    @Test
    void a_connection_reset_is_reported_as_pricing_unavailable() {
        pricing.stubFor(get(urlPathEqualTo("/v1/quotes/US0378331005"))
                .willReturn(aResponse().withFault(CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> client.latestQuote("US0378331005"))
                .isInstanceOf(PricingHttpClient.PricingUnavailableException.class);
    }
}
