package com.acme.invest.order.web;

import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import org.springframework.boot.test.json.JacksonTester;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JSON slice: only Jackson auto-configuration (with our spring.jackson.* settings and any
 * @JsonComponent) is loaded. Locks the wire format: decimals as strings, ISO-8601 instants,
 * nulls omitted. A contract change should break this test, not a mobile app in production.
 */
@JsonTest
class OrderResponseJsonTest {

    @Autowired
    JacksonTester<OrderResponse> json;

    @Test
    void serialisesMoneyFieldsAsStringsAndInstantAsIso8601() throws Exception {
        var response = new OrderResponse(UUID.fromString("00000000-0000-4000-8000-000000000042"),
                UUID.fromString("00000000-0000-4000-8000-000000000001"), "IE00B4L5Y983", Side.BUY,
                OrderType.MARKET, new BigDecimal("3.000001"), null, "EUR", OrderStatus.VALIDATED,
                BigDecimal.ZERO, Instant.parse("2026-01-05T09:30:00Z"));

        var written = json.write(response);

        assertThat(written).extractingJsonPathStringValue("$.quantity").isEqualTo("3.000001");
        assertThat(written).extractingJsonPathStringValue("$.createdAt").isEqualTo("2026-01-05T09:30:00Z");
        assertThat(written).doesNotHaveJsonPath("$.limitPrice");    // non_null inclusion
    }

    @Test
    void readsItsOwnOutput() throws Exception {
        String body = """
                {"orderId":"00000000-0000-4000-8000-000000000042","accountId":"00000000-0000-4000-8000-000000000001",
                 "isin":"IE00B4L5Y983","side":"SELL","type":"LIMIT","quantity":"1","limitPrice":"101.50",
                 "currency":"EUR","status":"FILLED","filledQuantity":"1","createdAt":"2026-01-05T09:30:00Z"}
                """;

        OrderResponse parsed = json.parseObject(body);

        assertThat(parsed.limitPrice()).isEqualByComparingTo("101.5"); // compare BigDecimal by value, not scale
    }
}
