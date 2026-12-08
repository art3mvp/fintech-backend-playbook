package com.acme.invest.order.web;

import com.acme.invest.order.app.OrderRejectedException;
import com.acme.invest.order.app.OrderService;
import com.acme.invest.order.app.PlaceOrderCommand;
import com.acme.invest.order.config.SecurityConfig;
import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web slice: only MVC infrastructure (controllers, @ControllerAdvice, filters, converters, Security
 * auto-config) is loaded; @Service/@Repository beans are NOT, so collaborators are mocked.
 * Fast (no DB, no Kafka, no server: MockMvc calls DispatcherServlet in-process).
 *
 * Not active here: the @Idempotent aspect (its auto-configuration is not part of the slice). That is
 * fine: this test is about HTTP mapping, validation, error bodies and authorization.
 *
 * @MockitoBean (Spring Framework 6.2 / Boot 3.4+) replaces Boot's @MockBean, which was deprecated in
 * 3.4 and removed in 4.0. Each distinct set of bean overrides is a distinct cached context.
 */
@WebMvcTest(OrderController.class)
@Import({SecurityConfig.class, AccountAccess.class})   // our chain + the @accountAccess bean used in SpEL
class OrderControllerWebMvcTest {

    private static final UUID ACCOUNT = UUID.fromString("7d1f6c4e-0000-4000-8000-000000000001");

    @Autowired
    MockMvc mvc;

    @MockitoBean
    OrderService orderService;

    @MockitoBean
    JwtDecoder jwtDecoder;   // the resource-server chain needs one at startup; jwt() below bypasses decoding

    @Test
    void placesLimitOrderForOwnAccount() throws Exception {
        given(orderService.place(any(PlaceOrderCommand.class))).willReturn(validatedOrder());

        mvc.perform(post("/api/v1/orders")
                        .with(trader(ACCOUNT))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validLimitOrderJson(ACCOUNT)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("VALIDATED"))
                .andExpect(jsonPath("$.quantity").value("10.5"));     // decimal as string
    }

    @Test
    void rejectsLimitOrderWithoutPriceWithProblemDetail() throws Exception {
        String body = """
                {"accountId":"%s","isin":"US0378331005","side":"BUY","type":"LIMIT",
                 "quantity":"10","currency":"USD"}
                """.formatted(ACCOUNT);

        mvc.perform(post("/api/v1/orders").with(trader(ACCOUNT))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://api.acme-invest.example/problems/validation-failed"))
                .andExpect(jsonPath("$.errors[0].field").value("limitPriceConsistent"));

        verifyNoInteractions(orderService);
    }

    @Test
    void mapsBusinessRejectionTo422WithReasonCode() throws Exception {
        given(orderService.place(any())).willThrow(new OrderRejectedException("NOTIONAL_LIMIT", "too big"));

        mvc.perform(post("/api/v1/orders").with(trader(ACCOUNT))
                        .contentType(MediaType.APPLICATION_JSON).content(validLimitOrderJson(ACCOUNT)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.reasonCode").value("NOTIONAL_LIMIT"));
    }

    @Test
    void returns401WithoutToken() throws Exception {
        mvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON).content(validLimitOrderJson(ACCOUNT)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void returns403WhenAccountIsNotInToken() throws Exception {
        UUID someoneElse = UUID.randomUUID();
        mvc.perform(post("/api/v1/orders").with(trader(ACCOUNT))
                        .contentType(MediaType.APPLICATION_JSON).content(validLimitOrderJson(someoneElse)))
                .andExpect(status().isForbidden());

        verifyNoInteractions(orderService);
    }

    /** A JWT with the write scope and an account_ids claim, injected straight into the SecurityContext. */
    private static RequestPostProcessor trader(UUID account) {
        return jwt()
                .jwt(token -> token.claim("account_ids", List.of(account.toString())))
                .authorities(new SimpleGrantedAuthority("SCOPE_orders:write"));
    }

    private static String validLimitOrderJson(UUID account) {
        return """
                {"accountId":"%s","isin":"US0378331005","side":"BUY","type":"LIMIT",
                 "quantity":"10.5","limitPrice":"189.25","currency":"USD"}
                """.formatted(account);
    }

    private static Order validatedOrder() {
        Order order = Order.newOrder(ACCOUNT, "US0378331005", Side.BUY, OrderType.LIMIT,
                new BigDecimal("10.5"), new BigDecimal("189.25"), Currency.getInstance("USD"),
                Instant.parse("2026-01-05T09:30:00Z"));
        order.transitionTo(OrderStatus.VALIDATED);
        return order;
    }
}
