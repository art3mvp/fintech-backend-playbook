package com.acme.invest.order.app;

import com.acme.invest.order.domain.OrderPlacedEvent;
import com.acme.invest.order.domain.OrderStatus;
import com.acme.invest.order.domain.OrderType;
import com.acme.invest.order.domain.Side;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Public contract on topic orders.v1. Versioned separately from the internal Spring event. */
public record OrderEventV1(UUID eventId, String eventType, UUID orderId, UUID accountId, String isin,
                           Side side, OrderType orderType, BigDecimal quantity, BigDecimal limitPrice,
                           String currency, OrderStatus status, Instant occurredAt) {

    public static OrderEventV1 placed(OrderPlacedEvent e) {
        return new OrderEventV1(UUID.randomUUID(), "ORDER_PLACED", e.orderId(), e.accountId(), e.isin(),
                e.side(), e.type(), e.quantity(), e.limitPrice(), e.currency().getCurrencyCode(),
                e.status(), e.occurredAt());
    }
}
