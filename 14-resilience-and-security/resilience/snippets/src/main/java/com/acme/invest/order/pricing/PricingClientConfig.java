package com.acme.invest.order.pricing;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;

/**
 * Transport timeouts for the pricing client. The Resilience4j time limiter gives up on the future,
 * but only the socket timeouts free the connection and the thread. Set both connect and read timeouts.
 *
 * Uses the JDK HttpClient-based factory from Spring Framework 6.1+ so it does not depend on which
 * Boot-level request-factory helper your Boot version offers (that API changed in Boot 3.4).
 */
@Configuration
class PricingClientConfig {

    @Bean
    RestClient pricingRestClient(RestClient.Builder builder,
                                 @Value("${acme.clients.pricing.base-url}") String baseUrl,
                                 @Value("${acme.clients.pricing.connect-timeout}") Duration connectTimeout,
                                 @Value("${acme.clients.pricing.read-timeout}") Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)      // TCP/TLS handshake budget
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);  // time to first response byte / per-request budget
        return builder
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
