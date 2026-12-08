package com.acme.invest.order.api;

import com.acme.invest.order.api.http.CursorCodec;
import com.acme.invest.order.config.SecurityConfig;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderExceptions.VersionMismatchException;
import com.acme.invest.order.domain.OrderService;
import com.acme.invest.order.domain.OrderService.CancelOutcome;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web-slice test: real MVC stack, real Jackson, real validation, real security rules and real exception handler;
 * the service is mocked. This is where HTTP contract details (status codes, headers, problem bodies) are pinned.
 * The idempotency filter is NOT in this slice (it needs a database); see IdempotencyIntegrationTest.
 */
@WebMvcTest(OrderController.class)
@Import({SecurityConfig.class, AccountAccessPolicy.class, OrderControllerTest.TestBeans.class})
class OrderControllerTest {

    private static final String ACCOUNT = "ACC-1";
    private static final UUID ORDER_ID = UUID.fromString("0b9d6f7e-3f7a-4c2e-9f1a-6a2f6d1c9e11");

    @Autowired
    MockMvc mvc;

    @MockitoBean   // Spring Framework 6.2+ replacement for Boot's deprecated @MockBean
    OrderService orderService;

    @MockitoBean   // never called: jwt() below bypasses decoding, but the resource-server config needs the bean
    JwtDecoder jwtDecoder;

    @TestConfiguration
    static class TestBeans {
        @Bean
        CursorCodec cursorCodec() {
            return new CursorCodec("test-secret-test-secret-test-secret!".getBytes(StandardCharsets.UTF_8));
        }
    }

    // ---- create ------------------------------------------------------------------------------------

    @Test
    void create_returns201_withLocationAndETag() throws Exception {
        when(orderService.place(any())).thenReturn(limitOrder(Order.OrderStatus.NEW, 0));

        mvc.perform(post("/v1/accounts/{accountId}/orders", ACCOUNT)
                        .with(customer("orders:write"))
                        .header("Idempotency-Key", "6f1c0a52-2b7e-4a4e-9d3f-1d2a3b4c5d6e")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isin":"US0378331005","side":"BUY","type":"LIMIT","quantity":"10",
                                 "limitPrice":{"amount":"185.20","currency":"USD"}}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", endsWith("/v1/orders/" + ORDER_ID)))
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.status").value("NEW"))
                .andExpect(jsonPath("$.limitPrice.amount").value("185.20"))   // string, not a float
                .andExpect(jsonPath("$._links.cancel.method").value("POST"));
    }

    @Test
    void create_withInvalidBody_returns400ProblemWithFieldErrors() throws Exception {
        mvc.perform(post("/v1/accounts/{accountId}/orders", ACCOUNT)
                        .with(customer("orders:write"))
                        .header("Idempotency-Key", "6f1c0a52-2b7e-4a4e-9d3f-1d2a3b4c5d6e")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isin":"NOT-AN-ISIN","side":"BUY","type":"LIMIT","quantity":"10"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://api.acme-invest.example/problems/validation-error"))
                .andExpect(jsonPath("$.errors[*].pointer", hasItem("#/isin")))
                .andExpect(jsonPath("$.errors[*].pointer", hasItem("#/limitPriceConsistent")));
        verifyNoInteractions(orderService);
    }

    @Test
    void create_withUnknownField_returns400() throws Exception {
        // fail-on-unknown-properties: a client cannot smuggle "status" into the create request
        mvc.perform(post("/v1/accounts/{accountId}/orders", ACCOUNT)
                        .with(customer("orders:write"))
                        .header("Idempotency-Key", "6f1c0a52-2b7e-4a4e-9d3f-1d2a3b4c5d6e")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isin":"US0378331005","side":"BUY","type":"MARKET","quantity":"10","status":"FILLED"}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void create_onSomeoneElsesAccount_returns403() throws Exception {
        mvc.perform(post("/v1/accounts/{accountId}/orders", "ACC-999")
                        .with(customer("orders:write"))
                        .header("Idempotency-Key", "6f1c0a52-2b7e-4a4e-9d3f-1d2a3b4c5d6e")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isin":"US0378331005","side":"BUY","type":"MARKET","quantity":"10"}
                                """))
                .andExpect(status().isForbidden());
        verifyNoInteractions(orderService);
    }

    @Test
    void create_withReadOnlyScope_returns403() throws Exception {
        mvc.perform(post("/v1/accounts/{accountId}/orders", ACCOUNT)
                        .with(customer("orders:read"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anyEndpoint_withoutToken_returns401() throws Exception {
        mvc.perform(get("/v1/orders/{id}", ORDER_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("WWW-Authenticate"));
    }

    // ---- read + conditional GET -------------------------------------------------------------------

    @Test
    void get_returnsETag_andPrivateNoCache() throws Exception {
        when(orderService.find(ORDER_ID)).thenReturn(Optional.of(limitOrder(Order.OrderStatus.ROUTED, 3)));

        mvc.perform(get("/v1/orders/{id}", ORDER_ID).with(customer("orders:read")))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"3\""))
                .andExpect(header().string("Cache-Control", "no-cache, private"))
                .andExpect(jsonPath("$.createdAt").value("2026-12-08T09:30:00Z"));   // ISO 8601, UTC
    }

    @Test
    void get_withMatchingIfNoneMatch_returns304() throws Exception {
        when(orderService.find(ORDER_ID)).thenReturn(Optional.of(limitOrder(Order.OrderStatus.ROUTED, 3)));

        mvc.perform(get("/v1/orders/{id}", ORDER_ID).with(customer("orders:read")).header("If-None-Match", "\"3\""))
                .andExpect(status().isNotModified())
                .andExpect(content().string(""));
    }

    @Test
    void get_orderOfAnotherCustomer_returns404_not403() throws Exception {
        var foreign = new Order(ORDER_ID, "ACC-999", "US0378331005", Order.Side.BUY, Order.OrderType.MARKET,
                BigDecimal.TEN, null, Order.OrderStatus.NEW, Instant.parse("2026-12-08T09:30:00Z"), 0);
        when(orderService.find(ORDER_ID)).thenReturn(Optional.of(foreign));

        mvc.perform(get("/v1/orders/{id}", ORDER_ID).with(customer("orders:read")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("https://api.acme-invest.example/problems/order-not-found"));
    }

    // ---- cancel + optimistic concurrency ------------------------------------------------------------

    @Test
    void cancel_withoutIfMatch_returns428() throws Exception {
        when(orderService.find(ORDER_ID)).thenReturn(Optional.of(limitOrder(Order.OrderStatus.NEW, 2)));

        mvc.perform(post("/v1/orders/{id}/cancel", ORDER_ID).with(customer("orders:write")))
                .andExpect(status().isPreconditionRequired());
    }

    @Test
    void cancel_withStaleIfMatch_returns412() throws Exception {
        when(orderService.find(ORDER_ID)).thenReturn(Optional.of(limitOrder(Order.OrderStatus.PARTIALLY_FILLED, 5)));
        when(orderService.cancel(ORDER_ID, 2)).thenThrow(new VersionMismatchException(ORDER_ID, 2, 5));

        mvc.perform(post("/v1/orders/{id}/cancel", ORDER_ID).with(customer("orders:write")).header("If-Match", "\"2\""))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.type").value("https://api.acme-invest.example/problems/precondition-failed"));
    }

    @Test
    void cancel_ofRoutedOrder_returns202_withStatusLocation() throws Exception {
        var routed = limitOrder(Order.OrderStatus.ROUTED, 4);
        when(orderService.find(ORDER_ID)).thenReturn(Optional.of(routed));
        when(orderService.cancel(eq(ORDER_ID), eq(4L))).thenReturn(new CancelOutcome.CancelRequested(routed));

        mvc.perform(post("/v1/orders/{id}/cancel", ORDER_ID).with(customer("orders:write")).header("If-Match", "\"4\""))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", endsWith("/v1/orders/" + ORDER_ID)))
                .andExpect(header().exists("Retry-After"));
    }

    // ---- list + cursor --------------------------------------------------------------------------------

    @Test
    void list_returnsNextCursor_whenMorePagesExist() throws Exception {
        when(orderService.list(any())).thenReturn(new OrderService.OrderSlice(List.of(limitOrder(Order.OrderStatus.NEW, 0)), true));

        mvc.perform(get("/v1/accounts/{accountId}/orders", ACCOUNT).param("limit", "1").with(customer("orders:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.hasMore").value(true))
                .andExpect(jsonPath("$.page.nextCursor").isString())
                .andExpect(jsonPath("$.page.next").isString());
    }

    @Test
    void list_withTamperedCursor_returns400() throws Exception {
        mvc.perform(get("/v1/accounts/{accountId}/orders", ACCOUNT).param("cursor", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
                        .with(customer("orders:read")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://api.acme-invest.example/problems/invalid-cursor"));
    }

    @Test
    void list_withLimitAboveMax_returns400() throws Exception {
        mvc.perform(get("/v1/accounts/{accountId}/orders", ACCOUNT).param("limit", "5000").with(customer("orders:read")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].parameter").value("limit"));
    }

    // ---------------------------------------------------------------------------------------------------

    private static JwtRequestPostProcessor customer(String scope) {
        return jwt()
                .jwt(j -> j.subject("cust-1").claim("acme_accounts", List.of(ACCOUNT)))
                .authorities(new SimpleGrantedAuthority("SCOPE_" + scope));
    }

    private static Order limitOrder(Order.OrderStatus status, long version) {
        return new Order(ORDER_ID, ACCOUNT, "US0378331005", Order.Side.BUY, Order.OrderType.LIMIT,
                new BigDecimal("10"), Money.of("185.20", "USD"), status,
                Instant.parse("2026-12-08T09:30:00Z"), version);
    }
}
