package com.acme.invest.order.idempotency;

import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * End-to-end over real HTTP (random port) + real PostgreSQL (Testcontainers), so the filter, the security chain
 * and the SQL are all exercised together. OrderService is mocked to count executions.
 * WebTestClient is used as a plain HTTP client here (needs spring-boot-starter-webflux on the TEST classpath only).
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"acme.api.cursor-secret=test-secret-test-secret-test-secret!", "DB_PASSWORD=unused"})
class IdempotencyIntegrationTest {

    @Container
    @ServiceConnection   // Boot 3.1+: wires spring.datasource.* to the container automatically
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String BODY = """
            {"isin":"US0378331005","side":"BUY","type":"MARKET","quantity":"10"}
            """;

    @Autowired
    WebTestClient http;

    @MockitoBean
    OrderService orderService;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @BeforeEach
    void authenticate() {
        // The real resource-server filter calls the decoder; we return a pre-built token for "token-cust-1".
        when(jwtDecoder.decode("token-cust-1")).thenReturn(Jwt.withTokenValue("token-cust-1")
                .header("alg", "none")
                .subject("cust-1")
                .claim("scope", "orders:write orders:read")   // -> SCOPE_orders:write, SCOPE_orders:read
                .claim("acme_accounts", List.of("ACC-1"))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
    }

    @Test
    void sameKeySamePayload_executesOnce_andReplaysTheSameResponse() {
        when(orderService.place(any())).thenReturn(newOrder());
        var key = UUID.randomUUID().toString();

        var first = create(key, BODY).expectStatus().isCreated().expectBody().returnResult();
        var second = create(key, BODY).expectStatus().isCreated()
                .expectHeader().valueEquals(IdempotencyFilter.REPLAYED_HEADER, "true")
                .expectBody().returnResult();

        assertThat(second.getResponseBody()).isEqualTo(first.getResponseBody());          // byte-identical
        assertThat(second.getResponseHeaders().getLocation()).isEqualTo(first.getResponseHeaders().getLocation());
        verify(orderService, times(1)).place(any());                                         // executed ONCE
    }

    @Test
    void sameKeyDifferentPayload_returns422_andDoesNotExecute() {
        when(orderService.place(any())).thenReturn(newOrder());
        var key = UUID.randomUUID().toString();

        create(key, BODY).expectStatus().isCreated();
        create(key, BODY.replace("\"10\"", "\"1000\""))
                .expectStatus().isEqualTo(422)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.type").isEqualTo("https://api.acme-invest.example/problems/idempotency-key-reused");

        verify(orderService, times(1)).place(any());
    }

    @Test
    void missingKey_returns400() {
        http.post().uri("/v1/accounts/ACC-1/orders")
                .header("Authorization", "Bearer token-cust-1")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(BODY)
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void concurrentDuplicate_whileFirstIsInFlight_returns409() throws Exception {
        var firstStarted = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        when(orderService.place(any())).thenAnswer(inv -> {
            firstStarted.countDown();
            releaseFirst.await(5, TimeUnit.SECONDS);   // keep the first request "in progress"
            return newOrder();
        });
        var key = UUID.randomUUID().toString();

        var first = CompletableFuture.supplyAsync(() -> create(key, BODY).returnResult(String.class));
        assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();

        create(key, BODY)
                .expectStatus().isEqualTo(409)
                .expectHeader().exists("Retry-After");

        releaseFirst.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS).getStatus().value()).isEqualTo(201);
        verify(orderService, times(1)).place(any());
    }

    private WebTestClient.ResponseSpec create(String key, String body) {
        return http.post().uri("/v1/accounts/ACC-1/orders")
                .header("Authorization", "Bearer token-cust-1")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange();
    }

    private static Order newOrder() {
        return new Order(UUID.randomUUID(), "ACC-1", "US0378331005", Order.Side.BUY, Order.OrderType.MARKET,
                new BigDecimal("10"), null, Order.OrderStatus.NEW, Instant.parse("2026-12-08T09:30:00Z"), 0);
    }
}
