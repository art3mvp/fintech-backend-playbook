package com.acme.invest.order.config;

import com.acme.invest.order.api.http.CursorCodec;
import com.acme.invest.order.idempotency.IdempotencyFilter;
import com.acme.invest.order.idempotency.IdempotencyStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Wiring for the HTTP-layer infrastructure. The idempotency filter is registered here (not as a @Component)
 * so that @WebMvcTest slices do not pick it up and need a database.
 */
@Configuration(proxyBeanMethods = false)
public class WebApiConfig {

    @Bean
    IdempotencyStore idempotencyStore(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        return new IdempotencyStore(jdbcClient, objectMapper);
    }

    @Bean
    FilterRegistrationBean<IdempotencyFilter> idempotencyFilter(IdempotencyStore store, ObjectMapper objectMapper) {
        var filter = new IdempotencyFilter(
                store,
                objectMapper,
                List.of("/v1/accounts/{accountId}/orders"),   // POST endpoints that create things
                Duration.ofSeconds(30),                        // lease: longer than the worst-case request time
                Duration.ofHours(24));                         // retention: longer than any client retry window
        var registration = new FilterRegistrationBean<>(filter);
        // Spring Security's filter chain is registered at order -100 by default; we must run after it
        // because the key is scoped by the authenticated principal.
        registration.setOrder(Ordered.LOWEST_PRECEDENCE - 100);
        registration.addUrlPatterns("/v1/*");
        return registration;
    }

    @Bean
    CursorCodec cursorCodec(@Value("${acme.api.cursor-secret}") String secret) {
        // Comes from a secret store (AWS Secrets Manager via spring-cloud-aws, or an env var injected by the platform).
        // Rotating it invalidates outstanding cursors: clients just restart from page one, acceptable.
        return new CursorCodec(secret.getBytes(StandardCharsets.UTF_8));
    }
}
