package com.acme.invest.order.client;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Outbound HTTP clients of order-service.
 * <p>
 * One RestClient per downstream, each with its OWN timeouts: a shared client with one generous timeout is how a
 * slow dependency ends up exhausting every thread. RestClient (Spring Framework 6.1+) is the synchronous,
 * fluent client to use for new code; RestTemplate is deprecated as of Spring Framework 7.0.
 * With virtual threads enabled, blocking calls are cheap, so there is no need for WebClient just for concurrency.
 */
@Configuration(proxyBeanMethods = false)
public class HttpClientsConfig {

    /** Shared by all clients: propagate correlation and make every call traceable. */
    @Bean
    RestClientCustomizer correlationHeaders() {
        return builder -> builder.requestInterceptor((request, body, execution) -> {
            var traceId = MDC.get("traceId");
            if (traceId != null) {
                request.getHeaders().set("X-Correlation-Id", traceId);
            }
            return execution.execute(request, body);
        });
        // In production also add an OAuth2 client-credentials interceptor here (Spring Security 6.4+ ships
        // OAuth2ClientHttpRequestInterceptor): service-to-service calls carry their own token, never the user's.
    }

    // Boot's RestClient.Builder bean is prototype-scoped: each injection is a fresh builder, so configuring one
    // client never leaks base URLs or factories into another.
    @Bean
    RestClient pricingRestClient(RestClient.Builder builder,
                                 @Value("${acme.clients.pricing.base-url:http://pricing-service}") String baseUrl) {
        return builder
                .baseUrl(baseUrl)
                .requestFactory(requestFactory(Duration.ofMillis(300), Duration.ofSeconds(1)))
                .defaultHeader("Accept", "application/json")
                .build();
    }

    @Bean
    RestClient executionRestClient(RestClient.Builder builder,
                                   @Value("${acme.clients.execution.base-url:http://execution-service}") String baseUrl) {
        return builder
                .baseUrl(baseUrl)
                .requestFactory(requestFactory(Duration.ofMillis(300), Duration.ofSeconds(3)))
                .build();
    }

    /** Declarative HTTP interface (Spring Framework 6.0+) backed by the configured RestClient. */
    @Bean
    QuoteApi quoteApi(@Qualifier("pricingRestClient") RestClient pricingRestClient) {
        var factory = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(pricingRestClient)).build();
        return factory.createClient(QuoteApi.class);
    }

    /**
     * Retry for idempotent reads.
     * - Exponential backoff with jitter: 100 ms, 200 ms (+/- 50 %). Jitter prevents synchronized retry storms when
     *   many instances fail at the same moment.
     * - Max 3 attempts in total (1 call + 2 retries). Retries multiply load on a struggling dependency; keep them few
     *   and make sure the total (attempts x timeout + backoff) fits inside the caller's own deadline.
     * - Only transient failures: I/O errors and timeouts, 502/503/504, 429. Never other 4xx: retrying a bad request
     *   just repeats the same answer.
     * - CallNotPermittedException (breaker open) is NOT retried: the breaker is telling us to fail fast.
     */
    @Bean
    Retry pricingRetry(RetryRegistry registry) {
        var config = RetryConfig.custom()
                .maxAttempts(3)
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(Duration.ofMillis(100), 2.0, 0.5))
                .retryOnException(isTransient())
                .ignoreExceptions(CallNotPermittedException.class)
                .build();
        return registry.retry("pricing", config);
    }

    static Predicate<Throwable> isTransient() {
        Set<Integer> retryable = Set.of(502, 503, 504);
        return t -> switch (t) {
            case ResourceAccessException e -> true;                       // connect/read timeout, connection reset
            case HttpServerErrorException e -> retryable.contains(e.getStatusCode().value());
            case HttpClientErrorException.TooManyRequests e -> true;       // ideally wait for Retry-After (see consuming-apis.md)
            default -> false;
        };
    }

    private static JdkClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        var httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)          // TCP + TLS handshake budget
                .build();
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);             // per-request budget for the response
        return factory;
    }
}
