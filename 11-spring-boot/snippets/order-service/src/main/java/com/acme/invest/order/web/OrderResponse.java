package com.acme.invest.order.web;

import com.acme.invest.order.domain.Order;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Decimals are serialised as JSON strings ("10.5"), not numbers: JavaScript clients parse JSON
 * numbers into IEEE-754 doubles and silently lose precision on prices and quantities.
 */
public record OrderResponse(
        UUID orderId,
        UUID accountId,
        String isin,
        Side side,
        OrderType type,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal quantity,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal limitPrice,
        String currency,
        OrderStatus status,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal filledQuantity,
        Instant createdAt) {

    public static OrderResponse from(Order o) {
        return new OrderResponse(o.getOrderId(), o.getAccountId(), o.getIsin(), o.getSide(), o.getType(),
                o.getQuantity(), o.getLimitPrice(), o.getCurrency().getCurrencyCode(), o.getStatus(),
                o.getFilledQuantity(), o.getCreatedAt());
    }
}
