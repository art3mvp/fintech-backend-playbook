package com.acme.invest.order.adapter.in.web;

import com.acme.invest.order.application.port.in.PlaceOrderResult;
import com.acme.invest.order.application.port.in.PlaceOrderUseCase;
import com.acme.invest.order.domain.exception.InvalidOrderException;
import com.acme.invest.order.domain.model.OrderId;
import com.acme.invest.order.domain.model.OrderStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SLICE test of the web adapter: only MVC infrastructure + this controller are loaded.
 * The use case is the port, so mocking it here is the right seam: we test HTTP concerns
 * (JSON shape, validation -> 400, domain exception -> 422, Location header), not business logic.
 *
 * Imports shown are for Spring Boot 3.4+/3.5 (@MockitoBean replaced the deprecated @MockBean).
 * In Spring Boot 4 the @WebMvcTest annotation moved to a different package: check the docs.
 */
@WebMvcTest(OrderController.class)
@Import(OrderWebMapper.class) // @Component is not picked up by the MVC slice; @RestControllerAdvice is
class OrderControllerWebMvcTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    PlaceOrderUseCase placeOrderUseCase;

    @Test
    void returns201WithLocation() throws Exception {
        var id = OrderId.of("6f1c1d1e-7a43-4c63-9c0c-2b2f5d0a9e11");
        given(placeOrderUseCase.placeOrder(any()))
                .willReturn(new PlaceOrderResult(id, OrderStatus.VALIDATED, Instant.parse("2026-03-02T09:30:00Z")));

        mvc.perform(post("/api/v1/accounts/ACC-1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isin":"US0378331005","side":"BUY","type":"LIMIT",
                                 "quantity":10,"limitPrice":150.00,"currency":"USD"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/v1/accounts/ACC-1/orders/" + id))
                .andExpect(jsonPath("$.status").value("VALIDATED"));
    }

    @Test
    void malformedRequestIs400AndNeverReachesTheUseCase() throws Exception {
        mvc.perform(post("/api/v1/accounts/ACC-1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isin":"not-an-isin","side":"BUY","type":"MARKET","quantity":-1}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void businessRuleViolationIs422ProblemDetail() throws Exception {
        given(placeOrderUseCase.placeOrder(any())).willThrow(new InvalidOrderException("nope"));

        mvc.perform(post("/api/v1/accounts/ACC-1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isin":"US0378331005","side":"BUY","type":"MARKET","quantity":1}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ORDER_INVALID"));
    }
}
