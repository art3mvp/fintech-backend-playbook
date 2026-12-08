package com.acme.invest.order.adapter.web;

import com.acme.invest.order.application.PlaceOrderCommand;
import com.acme.invest.order.application.PlaceOrderResult;
import com.acme.invest.order.application.PlaceOrderService;
import com.acme.invest.order.domain.Money;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web slice: only MVC infrastructure + this controller (+ advice, converters, validation).
 * No database, no Kafka. It tests what the unit test cannot: JSON mapping, validation, status
 * codes, headers, error bodies. The use case itself is mocked: it has its own unit tests.
 *
 * <p>@MockitoBean (Spring Framework 6.2+, Boot 3.4+) replaces Boot's deprecated @MockBean, which is
 * removed in Boot 4. Boot 3.4+ also offers MockMvcTester for AssertJ-style assertions.
 */
@WebMvcTest(OrderController.class)
class OrderControllerWebMvcTest {

    @Autowired MockMvc mvc;
    @MockitoBean PlaceOrderService placeOrder;

    private static final String VALID_LIMIT_BUY = """
            {
              "accountId": "acc-1",
              "isin": "US0378331005",
              "side": "BUY",
              "type": "LIMIT",
              "quantity": "10",
              "limitPrice": "150.25",
              "currency": "USD"
            }
            """;

    @Test
    void accepted_order_returns_201_with_location() throws Exception {
        given(placeOrder.place(any())).willReturn(new PlaceOrderResult.Accepted("ord-42"));

        mvc.perform(post("/v1/orders")
                        .header("Idempotency-Key", "8a4c6a2e-1f8e-4a37-9d53-2b7d1c0f9e11")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_LIMIT_BUY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/v1/orders/ord-42"))
                .andExpect(jsonPath("$.orderId").value("ord-42"))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void json_is_mapped_to_the_command_without_losing_decimal_precision() throws Exception {
        given(placeOrder.place(any())).willReturn(new PlaceOrderResult.Accepted("ord-42"));

        mvc.perform(post("/v1/orders").header("Idempotency-Key", "k-1")
                .contentType(MediaType.APPLICATION_JSON).content(VALID_LIMIT_BUY));

        var captor = ArgumentCaptor.forClass(PlaceOrderCommand.class);
        verify(placeOrder).place(captor.capture());
        assertThat(captor.getValue()).satisfies(cmd -> {
            assertThat(cmd.side()).isEqualTo(Side.BUY);
            assertThat(cmd.type()).isEqualTo(OrderType.LIMIT);
            assertThat(cmd.quantity()).isEqualByComparingTo("10");
            assertThat(cmd.limitPrice()).isEqualTo(Money.of("150.25", "USD"));
        });
    }

    @Test
    void business_rejection_is_a_422_problem_detail() throws Exception {
        given(placeOrder.place(any())).willReturn(new PlaceOrderResult.Rejected("ord-43", "INSUFFICIENT_FUNDS"));

        mvc.perform(post("/v1/orders").header("Idempotency-Key", "k-2")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_LIMIT_BUY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE))
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_FUNDS"))
                .andExpect(jsonPath("$.orderId").value("ord-43"));
    }

    @Test
    void invalid_payload_is_a_400_and_never_reaches_the_use_case() throws Exception {
        var negativeQuantityBadIsin = VALID_LIMIT_BUY.replace("\"10\"", "\"-1\"").replace("US0378331005", "NOT-AN-ISIN");

        mvc.perform(post("/v1/orders").header("Idempotency-Key", "k-3")
                        .contentType(MediaType.APPLICATION_JSON).content(negativeQuantityBadIsin))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(placeOrder);
    }

    @Test
    void missing_idempotency_key_is_a_400() throws Exception {
        mvc.perform(post("/v1/orders").contentType(MediaType.APPLICATION_JSON).content(VALID_LIMIT_BUY))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(placeOrder);
    }
}
