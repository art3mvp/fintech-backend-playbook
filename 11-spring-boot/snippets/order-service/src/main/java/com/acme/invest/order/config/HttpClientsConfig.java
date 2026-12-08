package com.acme.invest.order.config;

import com.acme.invest.order.pricing.PricingClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import java.net.http.HttpClient;

/**
 * RestClient (Spring 6.1 / Boot 3.2+) is the synchronous successor to RestTemplate, with a fluent API.
 * Always start from the auto-configured RestClient.Builder (not RestClient.create()): Boot customises
 * it with the observation registry (traces + http.client.requests metrics), message converters and
 * any RestClientCustomizer beans. The builder bean is prototype-scoped, so mutating it is safe.
 *
 * Timeouts are mandatory for every remote call: the JDK HttpClient has no read timeout by default.
 */
@Configuration(proxyBeanMethods = false)   // no inter-@Bean calls here, so skip the CGLIB subclass
public class HttpClientsConfig {

    @Bean
    RestClient pricingRestClient(RestClient.Builder builder, OrderServiceProperties props) {
        var pricing = props.pricing();
        var httpClient = HttpClient.newBuilder()
                .connectTimeout(pricing.connectTimeout())
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(pricing.readTimeout());
        return builder
                .baseUrl(pricing.baseUrl().toString())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                // Service-to-service auth: add Spring Security's OAuth2ClientHttpRequestInterceptor
                // (client-credentials) here instead of hand-rolling token handling.
                .build();
    }

    @Bean
    PricingClient pricingClient(RestClient pricingRestClient) {
        return HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(pricingRestClient))
                .build()
                .createClient(PricingClient.class);
    }
}
