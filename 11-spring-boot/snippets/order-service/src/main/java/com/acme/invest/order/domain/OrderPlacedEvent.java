package com.acme.invest.order.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

/** In-process Spring application event. Immutable snapshot, never the entity itself. */
public record OrderPlacedEvent(UUID orderId, UUID accountId, String isin, Side side, OrderType type,
                               BigDecimal quantity, BigDecimal limitPrice, Currency currency,
                               OrderStatus status, Instant occurredAt) {

    public static OrderPlacedEvent from(Order o, Instant now) {
        return new OrderPlacedEvent(o.getOrderId(), o.getAccountId(), o.getIsin(), o.getSide(), o.getType(),
                o.getQuantity(), o.getLimitPrice(), o.getCurrency(), o.getStatus(), now);
    }
}
