package com.acme.invest.order.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

/** Layered wiring is mostly component scan; config only holds infrastructure beans. */
@Configuration
public class AppConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    RestClient portfolioRestClient(RestClient.Builder builder,
                                   @Value("${acme.downstream.portfolio-base-url}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(timeouts()).build();
    }

    @Bean
    RestClient pricingRestClient(RestClient.Builder builder,
                                 @Value("${acme.downstream.pricing-base-url}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(timeouts()).build();
    }

    private static SimpleClientHttpRequestFactory timeouts() {
        var f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(Duration.ofMillis(500));
        f.setReadTimeout(Duration.ofSeconds(2));
        return f;
    }
}
